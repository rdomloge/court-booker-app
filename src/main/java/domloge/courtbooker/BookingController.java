package domloge.courtbooker;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;

@RestController
@RequestMapping("/api/run")
public class BookingController {

    private static final Logger logger = LoggerFactory.getLogger(BookingController.class);

    private final BetterApiClient betterApiClient;
    private final BookingStrategy bookingStrategy;

    @Value("${USER_NAME}")
    private String username;

    @Value("${PASSWORD}")
    private String password;

    @Value("${booking.confirm:false}")
    private boolean confirmBooking;

    private final ExecutorService runExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService sseExecutor = Executors.newCachedThreadPool();
    private final Map<String, RunLog> runs = new ConcurrentHashMap<>();

    public BookingController(BetterApiClient betterApiClient, BookingStrategy bookingStrategy) {
        this.betterApiClient = betterApiClient;
        this.bookingStrategy = bookingStrategy;
    }

    @PostMapping("/start")
    public Map<String, String> startRun() {
        String runId = UUID.randomUUID().toString();
        RunLog log = new RunLog();
        runs.put(runId, log);

        runExecutor.submit(() -> {
            try {
                if (confirmBooking) {
                    log.append("=== Logging in ===");
                    BetterApiClient.LoginResponse loginResponse = betterApiClient.login(username, password);
                    if (!"success".equals(loginResponse.status())) {
                        log.fail("Login failed!");
                        return;
                    }
                    log.append("Logged in as: " + loginResponse.user().first_name() + " " + loginResponse.user().last_name());
                }

                List<BookingResult> results = bookingStrategy.execute(betterApiClient, confirmBooking, log);

                log.append("\n=== Results ===");
                if (results.isEmpty()) {
                    log.append("No bookings made.");
                } else {
                    for (BookingResult result : results) {
                        log.appendf("  %s - %s | Cart: %s",
                            result.time(),
                            result.courtName(),
                            result.cartResponse() != null ? result.cartResponse() : "dry-run");
                    }
                }
                log.complete();
            } catch (Exception e) {
                logger.error("Run failed", e);
                log.fail(e.getMessage());
            }
        });

        return Map.of("runId", runId);
    }

    @GetMapping(value = "/{runId}/log", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamLog(@PathVariable String runId) {
        RunLog log = runs.get(runId);
        SseEmitter emitter = new SseEmitter(5 * 60 * 1000L);

        if (log == null) {
            sseExecutor.submit(() -> {
                try {
                    emitter.send(SseEmitter.event().name("error").data("Unknown runId"));
                    emitter.complete();
                } catch (Exception ignored) {}
            });
            return emitter;
        }

        sseExecutor.submit(() -> {
            int cursor = 0;
            try {
                while (true) {
                    List<String> newLines = log.getLinesSince(cursor);
                    for (String line : newLines) {
                        emitter.send(SseEmitter.event().name("log").data(line));
                        cursor++;
                    }

                    if (log.getStatus() != RunLog.Status.RUNNING) {
                        emitter.send(SseEmitter.event().name("status").data(log.getStatus().name()));
                        emitter.complete();
                        return;
                    }

                    Thread.sleep(200);
                }
            } catch (Exception e) {
                emitter.completeWithError(e);
            }
        });

        return emitter;
    }
}
