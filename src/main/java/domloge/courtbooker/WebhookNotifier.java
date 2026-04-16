package domloge.courtbooker;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

@Service
public class WebhookNotifier {

    private static final Logger logger = LoggerFactory.getLogger(WebhookNotifier.class);

    private final String webhookUrl;
    private final HttpClient httpClient;

    public WebhookNotifier(@Value("${notifications.webhook.url:}") String webhookUrl) {
        this.webhookUrl = webhookUrl;
        this.httpClient = HttpClient.newHttpClient();
    }

    public void notify(String strategyName, RunLog log) {
        if (webhookUrl == null || webhookUrl.isBlank()) {
            logger.debug("No webhook URL configured, skipping notification");
            return;
        }

        try {
            String statusEmoji = log.getStatus() == RunLog.Status.COMPLETED ? "\u2705" : "\u274C";
            String statusText = log.getStatus().name();

            StringBuilder summary = new StringBuilder();
            summary.append(statusEmoji).append(" **").append(strategyName).append("** — ").append(statusText).append("\n");
            summary.append("```\n");
            for (String line : log.getLines()) {
                summary.append(line).append("\n");
            }
            summary.append("```");

            String content = summary.toString();
            if (content.length() > 1900) {
                content = content.substring(0, 1900) + "\n...```";
            }

            String json = "{\"content\":" + escapeJson(content) + "}";

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(webhookUrl))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                logger.info("Webhook notification sent for '{}' ({})", strategyName, statusText);
            } else {
                logger.warn("Webhook returned status {}: {}", response.statusCode(), response.body());
            }
        } catch (Exception e) {
            logger.error("Failed to send webhook notification: {}", e.getMessage());
        }
    }

    private static String escapeJson(String value) {
        return "\"" + value
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t")
                + "\"";
    }
}
