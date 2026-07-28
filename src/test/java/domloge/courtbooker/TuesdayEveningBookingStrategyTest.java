package domloge.courtbooker;

import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class TuesdayEveningBookingStrategyTest {

    private final TuesdayEveningBookingStrategy strategy = new TuesdayEveningBookingStrategy();

    private static BetterApiClient.TimeSlot slot(String start, boolean bookable) {
        return new BetterApiClient.TimeSlot(
            new BetterApiClient.TimeFormat(null, start),
            new BetterApiClient.TimeFormat(null, start),
            "40min", null, "ck-" + start, 0L, null,
            bookable ? new BetterApiClient.ActionToShow("BOOK", null) : null,
            "badminton", "2026-08-04", "venue", "Multiple",
            bookable ? 4 : 0, "Badminton", false);
    }

    private static Map<String, BetterApiClient.TimeSlot> mapOf(BetterApiClient.TimeSlot... slots) {
        Map<String, BetterApiClient.TimeSlot> byTime = new LinkedHashMap<>();
        for (BetterApiClient.TimeSlot slot : slots) {
            byTime.put(slot.starts_at().format_24_hour(), slot);
        }
        return byTime;
    }

    @Test
    void selectCandidateSlots_multipleTuesdayTimesBookable_returnsAllInPriorityOrder() {
        Map<String, BetterApiClient.TimeSlot> slots = mapOf(
            slot("21:00", true),
            slot("19:40", true),
            slot("20:20", false),
            slot("19:00", true));

        List<BetterApiClient.TimeSlot> candidates = strategy.selectCandidateSlots(slots);

        assertEquals(3, candidates.size());
        assertEquals("19:00", candidates.get(0).starts_at().format_24_hour());
        assertEquals("19:40", candidates.get(1).starts_at().format_24_hour());
        assertEquals("21:00", candidates.get(2).starts_at().format_24_hour());
    }

    @Test
    void selectCandidateSlots_preferredSlotNotBookable_excludesIt() {
        Map<String, BetterApiClient.TimeSlot> slots = mapOf(
            slot("19:00", false),
            slot("19:40", true));

        List<BetterApiClient.TimeSlot> candidates = strategy.selectCandidateSlots(slots);

        assertEquals(1, candidates.size());
        assertEquals("19:40", candidates.get(0).starts_at().format_24_hour());
    }

    @Test
    void selectCandidateSlots_noDesiredSlotsBookable_returnsEmptyList() {
        Map<String, BetterApiClient.TimeSlot> slots = mapOf(
            slot("19:00", false),
            slot("19:40", false),
            slot("18:20", true));

        assertTrue(strategy.selectCandidateSlots(slots).isEmpty());
    }

    @Test
    void targetDate_always_isATuesday() {
        assertEquals(DayOfWeek.TUESDAY, strategy.targetDate().getDayOfWeek());
    }
}
