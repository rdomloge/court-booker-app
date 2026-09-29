package domloge.courtbooker;

import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class TuesdayEve1940BookingStrategyTest {

    private final TuesdayEve1940BookingStrategy strategy = new TuesdayEve1940BookingStrategy();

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
    void selectCandidateSlots_allTuesdayTimesBookable_returns1940FirstThen2020Then1900Then2100() {
        Map<String, BetterApiClient.TimeSlot> slots = mapOf(
            slot("19:00", true),
            slot("19:40", true),
            slot("20:20", true),
            slot("21:00", true));

        List<BetterApiClient.TimeSlot> candidates = strategy.selectCandidateSlots(slots);

        assertEquals(4, candidates.size());
        assertEquals("19:40", candidates.get(0).starts_at().format_24_hour());
        assertEquals("20:20", candidates.get(1).starts_at().format_24_hour());
        assertEquals("19:00", candidates.get(2).starts_at().format_24_hour());
        assertEquals("21:00", candidates.get(3).starts_at().format_24_hour());
    }

    @Test
    void selectCandidateSlots_topPreferenceNotBookable_returnsRemainderInPriorityOrder() {
        Map<String, BetterApiClient.TimeSlot> slots = mapOf(
            slot("19:00", true),
            slot("19:40", false),
            slot("20:20", true));

        List<BetterApiClient.TimeSlot> candidates = strategy.selectCandidateSlots(slots);

        assertEquals(2, candidates.size());
        assertEquals("20:20", candidates.get(0).starts_at().format_24_hour());
        assertEquals("19:00", candidates.get(1).starts_at().format_24_hour());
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

    @Test
    void getName_always_differsFrom1900Strategy() {
        assertNotEquals(new TuesdayEve1900BookingStrategy().getName(), strategy.getName());
    }
}
