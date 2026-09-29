package domloge.courtbooker;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

public class WebhookNotifierTest {

    private WireMockServer wireMockServer;

    @BeforeEach
    void setUp() {
        wireMockServer = new WireMockServer(0);
        wireMockServer.start();
        WireMock.configureFor("localhost", wireMockServer.port());
    }

    @AfterEach
    void tearDown() {
        if (wireMockServer != null) {
            wireMockServer.stop();
        }
    }

    private String webhookUrl() {
        return "http://localhost:" + wireMockServer.port() + "/hook";
    }

    private WebhookNotifier createNotifier() {
        return new WebhookNotifier(webhookUrl());
    }

    private WebhookNotifier createNotifierWithNoUrl() {
        return new WebhookNotifier("");
    }

    @Test
    void notify_noWebhookUrl_doesNothing() {
        WebhookNotifier notifier = createNotifierWithNoUrl();
        RunLog log = new RunLog();
        log.complete();

        notifier.notify("TestStrategy", log);
    }

    @Test
    void notify_nullWebhookUrl_doesNothing() {
        WebhookNotifier notifier = new WebhookNotifier(null);
        RunLog log = new RunLog();
        log.complete();

        notifier.notify("TestStrategy", log);
    }

    @Test
    void notify_blankWebhookUrl_doesNothing() {
        WebhookNotifier notifier = new WebhookNotifier("   ");
        RunLog log = new RunLog();
        log.complete();

        notifier.notify("TestStrategy", log);
    }

    @Test
    void notify_successSendsPost() {
        WireMock.stubFor(post(urlEqualTo("/hook"))
            .willReturn(aResponse().withStatus(200)));

        WebhookNotifier notifier = createNotifier();
        RunLog log = new RunLog();
        log.append("Looking for slots...\n");
        log.append("Found 2 slots\n");
        log.complete();

        notifier.notify("TuesdayEvening", log);

        WireMock.verify(postRequestedFor(urlEqualTo("/hook"))
            .withHeader("Content-Type", equalTo("application/json"))
            .withRequestBody(containing("\"content\"")));
    }

    @Test
    void notify_completedStatus_includesCheckmarkEmoji() {
        WireMock.stubFor(post(urlEqualTo("/hook"))
            .willReturn(aResponse().withStatus(200)));

        WebhookNotifier notifier = createNotifier();
        RunLog log = new RunLog();
        log.complete();

        notifier.notify("MondayEvening", log);

        WireMock.verify(postRequestedFor(urlEqualTo("/hook"))
            .withRequestBody(containing("✅"))
            .withRequestBody(containing("MondayEvening"))
            .withRequestBody(containing("COMPLETED")));
    }

    @Test
    void notify_failedStatus_includesCrossEmoji() {
        WireMock.stubFor(post(urlEqualTo("/hook"))
            .willReturn(aResponse().withStatus(200)));

        WebhookNotifier notifier = createNotifier();
        RunLog log = new RunLog();
        log.fail("no slots available");

        notifier.notify("SaturdayMorning", log);

        WireMock.verify(postRequestedFor(urlEqualTo("/hook"))
            .withRequestBody(containing("❌"))
            .withRequestBody(containing("SaturdayMorning"))
            .withRequestBody(containing("FAILED")));
    }

    @Test
    void notify_logLines_areIncludedInBody() {
        WireMock.stubFor(post(urlEqualTo("/hook"))
            .willReturn(aResponse().withStatus(200)));

        WebhookNotifier notifier = createNotifier();
        RunLog log = new RunLog();
        log.append("Step 1: connecting\n");
        log.append("Step 2: found court\n");
        log.complete();

        notifier.notify("TestStrategy", log);

        WireMock.verify(postRequestedFor(urlEqualTo("/hook"))
            .withRequestBody(containing("Step 1: connecting"))
            .withRequestBody(containing("Step 2: found court")));
    }

    @Test
    void notify_longContent_truncatesTo1900Chars() {
        WireMock.stubFor(post(urlEqualTo("/hook"))
            .willReturn(aResponse().withStatus(200)));

        WebhookNotifier notifier = createNotifier();
        RunLog log = new RunLog();
        for (int i = 0; i < 100; i++) {
            log.append("This is a very long log line number " + i + " that adds up characters\n");
        }
        log.complete();

        notifier.notify("TestStrategy", log);

        WireMock.verify(postRequestedFor(urlEqualTo("/hook"))
            .withRequestBody(containing("\\n...```")));
    }

    @Test
    void notify_specialChars_areEscapedInJson() {
        WireMock.stubFor(post(urlEqualTo("/hook"))
            .willReturn(aResponse().withStatus(200)));

        WebhookNotifier notifier = createNotifier();
        RunLog log = new RunLog();
        log.append("Message with \"quotes\" and back\\slash\n");
        log.complete();

        notifier.notify("TestStrategy", log);

        WireMock.verify(postRequestedFor(urlEqualTo("/hook"))
            .withRequestBody(containing("\\\"quotes\\\""))
            .withRequestBody(containing("back\\\\slash")));
    }

    @Test
    void notify_http4xx_logsWarning() {
        WireMock.stubFor(post(urlEqualTo("/hook"))
            .willReturn(aResponse().withStatus(404)));

        WebhookNotifier notifier = createNotifier();
        RunLog log = new RunLog();
        log.complete();

        notifier.notify("TestStrategy", log);

        WireMock.verify(postRequestedFor(urlEqualTo("/hook")));
    }

    @Test
    void notify_serverError_doesNotThrow() {
        WireMock.stubFor(post(urlEqualTo("/hook"))
            .willReturn(aResponse().withStatus(500)));

        WebhookNotifier notifier = createNotifier();
        RunLog log = new RunLog();
        log.complete();

        assertDoesNotThrow(() -> notifier.notify("TestStrategy", log));
    }

    @Test
    void notify_connectionFailure_doesNotThrow() {
        WebhookNotifier notifier = new WebhookNotifier("http://localhost:1/invalid");
        RunLog log = new RunLog();
        log.complete();

        assertDoesNotThrow(() -> notifier.notify("TestStrategy", log));
    }

    @Test
    void notify_runningStatus_includesRunningText() {
        WireMock.stubFor(post(urlEqualTo("/hook"))
            .willReturn(aResponse().withStatus(200)));

        WebhookNotifier notifier = createNotifier();
        RunLog log = new RunLog();
        log.append("In progress\n");

        notifier.notify("TestStrategy", log);

        WireMock.verify(postRequestedFor(urlEqualTo("/hook"))
            .withRequestBody(containing("RUNNING")));
    }
}
