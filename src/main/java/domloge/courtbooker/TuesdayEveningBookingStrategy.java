package domloge.courtbooker;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Component
public class TuesdayEveningBookingStrategy implements BookingStrategy {

    @Value("${booking.venue:basingstoke-sports-centre}")
    private String venue;

    @Value("${booking.activity:badminton-40min}")
    private String activity;

    @Override
    public List<BookingResult> execute(BetterApiClient client, boolean confirm) {
        List<BookingResult> results = new ArrayList<>();

        try {
            // Step 1: Calculate next Tuesday
            LocalDate nextTuesday = LocalDate.now().with(TemporalAdjusters.next(DayOfWeek.TUESDAY));
            System.out.println("=== Tuesday Evening Strategy ===");
            System.out.println("Target date: " + nextTuesday);

            // Step 2: Get availability
            System.out.println("\n=== Fetching availability ===");
            BetterApiClient.AvailabilityResponse availability = client.getAvailability(venue, activity, nextTuesday);

            // Index available time slots by start time
            Map<String, BetterApiClient.TimeSlot> slotsByTime = availability.data().stream()
                .collect(Collectors.toMap(
                    s -> s.starts_at().format_24_hour(),
                    Function.identity(),
                    (a, b) -> a
                ));

            System.out.println("\nAll time slots:");
            for (BetterApiClient.TimeSlot slot : availability.data()) {
                String status = slot.action_to_show() != null && slot.action_to_show().status() != null
                    ? slot.action_to_show().status() : "FULL";
                System.out.printf("  %s - %s | Spaces: %d | %s%n",
                    slot.starts_at().format_24_hour(),
                    slot.ends_at().format_24_hour(),
                    slot.spaces(),
                    status);
            }

            // Step 3: Find target slots
            BetterApiClient.TimeSlot slot1940 = getBookableSlot(slotsByTime, "19:40");
            BetterApiClient.TimeSlot slot2020 = getBookableSlot(slotsByTime, "20:20");
            BetterApiClient.TimeSlot slot1900 = getBookableSlot(slotsByTime, "19:00");

            // Step 4: Select up to 2 slots based on priority rules
            List<BetterApiClient.TimeSlot> selectedSlots = new ArrayList<>();

            if (slot1940 != null && slot2020 != null) {
                selectedSlots.add(slot1940);
                selectedSlots.add(slot2020);
            } else if (slot1940 != null) {
                selectedSlots.add(slot1940);
                if (slot1900 != null) {
                    selectedSlots.add(slot1900);
                }
            } else if (slot2020 != null) {
                if (slot1900 != null) {
                    selectedSlots.add(slot1900);
                }
                selectedSlots.add(slot2020);
            } else if (slot1900 != null) {
                selectedSlots.add(slot1900);
            }

            if (selectedSlots.isEmpty()) {
                System.out.println("\nNo suitable slots available for Tuesday evening.");
                return results;
            }

            System.out.println("\nSelected slots:");
            for (BetterApiClient.TimeSlot slot : selectedSlots) {
                System.out.printf("  %s - %s%n",
                    slot.starts_at().format_24_hour(),
                    slot.ends_at().format_24_hour());
            }

            // Step 5 & 6: For each slot, get courts and pick preferred court
            List<BetterApiClient.CourtSlot> courtsToBook = new ArrayList<>();
            for (BetterApiClient.TimeSlot timeSlot : selectedSlots) {
                System.out.println("\n=== Getting courts for " + timeSlot.starts_at().format_24_hour() + " ===");
                BetterApiClient.SlotsResponse slotsResponse = client.getSlots(
                    venue,
                    activity,
                    nextTuesday.toString(),
                    timeSlot.starts_at().format_24_hour(),
                    timeSlot.ends_at().format_24_hour(),
                    timeSlot.composite_key()
                );

                System.out.println("Available courts:");
                for (BetterApiClient.CourtSlot court : slotsResponse.data()) {
                    String status = court.action_to_show() != null && court.action_to_show().status() != null
                        ? court.action_to_show().status() : "FULL";
                    System.out.printf("  %s | %s | Spaces: %d | %s%n",
                        court.location().name(),
                        court.price().formatted(),
                        court.spaces(),
                        status);
                }

                BetterApiClient.CourtSlot selectedCourt = pickCourt(slotsResponse.data());
                if (selectedCourt != null) {
                    courtsToBook.add(selectedCourt);
                    System.out.println("  -> Selected: " + selectedCourt.location().name());
                } else {
                    System.out.println("  -> No available courts for this slot");
                }
            }

            if (courtsToBook.isEmpty()) {
                System.out.println("\nNo courts available to book.");
                return results;
            }

            // Step 7 & 8: Book or dry-run
            if (confirm) {
                System.out.println("\n=== Logging in ===");
                // Login is handled by the caller passing credentials; strategy uses client directly
                // Client should already be authenticated at this point, or we login here
                // The plan says login moves into the strategy

                for (BetterApiClient.CourtSlot court : courtsToBook) {
                    System.out.println("\n=== Adding to cart: " + court.location().name()
                        + " at " + court.starts_at().format_24_hour() + " ===");
                    BetterApiClient.CartResponse cartResponse = client.addToCart(court);
                    System.out.println("Cart response: " + cartResponse);
                    results.add(new BookingResult(
                        court.starts_at().format_24_hour(),
                        court.location().name(),
                        cartResponse
                    ));
                }
            } else {
                System.out.println("\n=== DRY RUN - Would book the following: ===");
                for (BetterApiClient.CourtSlot court : courtsToBook) {
                    System.out.printf("  %s at %s on %s%n",
                        court.location().name(),
                        court.starts_at().format_24_hour(),
                        nextTuesday);
                    results.add(new BookingResult(
                        court.starts_at().format_24_hour(),
                        court.location().name(),
                        null
                    ));
                }
                System.out.println("(set booking.confirm=true to actually book)");
            }
        } catch (Exception e) {
            System.err.println("Strategy error: " + e.getMessage());
            e.printStackTrace();
        }

        return results;
    }

    private BetterApiClient.TimeSlot getBookableSlot(Map<String, BetterApiClient.TimeSlot> slotsByTime, String time) {
        BetterApiClient.TimeSlot slot = slotsByTime.get(time);
        if (slot != null
                && slot.action_to_show() != null
                && "BOOK".equals(slot.action_to_show().status())
                && slot.spaces() > 0) {
            return slot;
        }
        return null;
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
