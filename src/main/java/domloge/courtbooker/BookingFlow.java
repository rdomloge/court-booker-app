package domloge.courtbooker;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class BookingFlow {

    @Value("${booking.venue:basingstoke-sports-centre}")
    private String venue;

    @Value("${booking.activity:badminton-40min}")
    private String activity;

    private static final long RETRY_INTERVAL_MS = 3000;
    private static final long RETRY_TIMEOUT_MS = 2 * 60 * 1000;
    private static final String RETRYABLE_MESSAGE = "The date should be within the valid days you are able to view";

    public List<BookingResult> execute(BetterApiClient client, boolean confirm, RunLog log,
                                       BookingStrategy strategy) {
        List<BookingResult> results = new ArrayList<>();
        LocalDate targetDate = strategy.targetDate();

        try {
            log.append("=== " + strategy.getName() + " ===");
            log.append("Target date: " + targetDate);

            List<BetterApiClient.TimeSlot> selectedSlots = fetchAndSelectSlots(client, log, targetDate, strategy);
            if (selectedSlots.isEmpty()) {
                log.append("\nNo suitable slots available.");
                return results;
            }

            List<BetterApiClient.CourtSlot> courtsToBook = selectCourts(client, log, targetDate, selectedSlots);
            if (courtsToBook.isEmpty()) {
                log.append("\nNo courts available to book.");
                return results;
            }

            if (confirm) {
                bookCourts(client, log, courtsToBook, results);
            } else {
                dryRun(log, targetDate, courtsToBook, results);
            }
        } catch (Exception e) {
            log.fail("Strategy error: " + e.getMessage());
        }

        return results;
    }

    private List<BetterApiClient.TimeSlot> fetchAndSelectSlots(BetterApiClient client, RunLog log,
                                                                LocalDate targetDate, BookingStrategy strategy) throws Exception {
        log.append("\n=== Fetching availability ===");

        BetterApiClient.AvailabilityResponse availability = fetchAvailabilityWithRetry(client, log, targetDate);

        Map<String, BetterApiClient.TimeSlot> slotsByTime = availability.data().stream()
            .collect(Collectors.toMap(
                s -> s.starts_at().format_24_hour(),
                Function.identity(),
                (a, b) -> a
            ));

        log.append("\nAll time slots:");
        for (BetterApiClient.TimeSlot slot : availability.data()) {
            String status = slot.action_to_show() != null && slot.action_to_show().status() != null
                ? slot.action_to_show().status() : "FULL";
            log.appendf("  %s - %s | Spaces: %d | %s",
                slot.starts_at().format_24_hour(),
                slot.ends_at().format_24_hour(),
                slot.spaces(),
                status);
        }

        List<BetterApiClient.TimeSlot> selectedSlots = strategy.selectSlots(slotsByTime);

        if (!selectedSlots.isEmpty()) {
            log.append("\nSelected slots:");
            for (BetterApiClient.TimeSlot slot : selectedSlots) {
                log.appendf("  %s - %s",
                    slot.starts_at().format_24_hour(),
                    slot.ends_at().format_24_hour());
            }
        }

        return selectedSlots;
    }

    private BetterApiClient.AvailabilityResponse fetchAvailabilityWithRetry(BetterApiClient client, RunLog log,
                                                                            LocalDate targetDate) throws Exception {
        long deadline = System.currentTimeMillis() + RETRY_TIMEOUT_MS;
        int attempt = 0;

        while (true) {
            attempt++;
            try {
                return client.getAvailability(venue, activity, targetDate);
            } catch (Exception e) {
                if (e.getMessage() != null && e.getMessage().contains(RETRYABLE_MESSAGE)
                        && System.currentTimeMillis() < deadline) {
                    log.appendf("  Attempt %d failed (date not yet available). Retrying in %ds...",
                        attempt, RETRY_INTERVAL_MS / 1000);
                    Thread.sleep(RETRY_INTERVAL_MS);
                } else {
                    throw e;
                }
            }
        }
    }

    private List<BetterApiClient.CourtSlot> selectCourts(BetterApiClient client, RunLog log,
                                                          LocalDate targetDate,
                                                          List<BetterApiClient.TimeSlot> selectedSlots) throws Exception {
        List<BetterApiClient.CourtSlot> courtsToBook = new ArrayList<>();

        for (BetterApiClient.TimeSlot timeSlot : selectedSlots) {
            log.append("\n=== Getting courts for " + timeSlot.starts_at().format_24_hour() + " ===");
            BetterApiClient.SlotsResponse slotsResponse = client.getSlots(
                venue,
                activity,
                targetDate.toString(),
                timeSlot.starts_at().format_24_hour(),
                timeSlot.ends_at().format_24_hour(),
                timeSlot.composite_key()
            );

            log.append("Available courts:");
            for (BetterApiClient.CourtSlot court : slotsResponse.data()) {
                String status = court.action_to_show() != null && court.action_to_show().status() != null
                    ? court.action_to_show().status() : "FULL";
                log.appendf("  %s | %s | Spaces: %d | %s",
                    court.location().name(),
                    court.price().formatted(),
                    court.spaces(),
                    status);
            }

            BetterApiClient.CourtSlot selectedCourt = pickCourt(slotsResponse.data());
            if (selectedCourt != null) {
                courtsToBook.add(selectedCourt);
                log.append("  -> Selected: " + selectedCourt.location().name());
            } else {
                log.append("  -> No available courts for this slot");
            }
        }

        return courtsToBook;
    }

    private void bookCourts(BetterApiClient client, RunLog log,
                            List<BetterApiClient.CourtSlot> courtsToBook, List<BookingResult> results) throws Exception {
        log.append("\n=== Booking ===");

        for (BetterApiClient.CourtSlot court : courtsToBook) {
            log.append("\n=== Adding to cart: " + court.location().name()
                + " at " + court.starts_at().format_24_hour() + " ===");
            BetterApiClient.CartResponse cartResponse = client.addToCart(court);
            // log.append("Cart response: " + cartResponse);
            results.add(new BookingResult(
                court.starts_at().format_24_hour(),
                court.location().name(),
                cartResponse
            ));
        }

        client.checkout("Daily Racquets", 0, log);
    }

    private void dryRun(RunLog log, LocalDate targetDate,
                        List<BetterApiClient.CourtSlot> courtsToBook, List<BookingResult> results) {
        log.append("\n=== DRY RUN - Would book the following: ===");
        for (BetterApiClient.CourtSlot court : courtsToBook) {
            log.appendf("  %s at %s on %s",
                court.location().name(),
                court.starts_at().format_24_hour(),
                targetDate);
            results.add(new BookingResult(
                court.starts_at().format_24_hour(),
                court.location().name(),
                null
            ));
        }
        log.append("(set booking.confirm=true to actually book)");
    }

    private BetterApiClient.CourtSlot pickCourt(List<BetterApiClient.CourtSlot> courts) {
        BetterApiClient.CourtSlot fallback = null;

        for (BetterApiClient.CourtSlot court : courts) {
            if (court.action_to_show() == null
                    || !"BOOK".equals(court.action_to_show().status())
                    || court.spaces() <= 0) {
                continue;
            }

            String name = court.location().name();
            // Prefer courts 2-5, court 1 as last resort
            if (name != null && !name.contains("1")) {
                return court;
            }
            if (fallback == null) {
                fallback = court;
            }
        }

        return fallback;
    }
}
