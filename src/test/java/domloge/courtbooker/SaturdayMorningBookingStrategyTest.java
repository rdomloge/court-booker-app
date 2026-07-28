package domloge.courtbooker;

import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class SaturdayMorningBookingStrategyTest {

    private final SaturdayMorningBookingStrategy strategy = new SaturdayMorningBookingStrategy();

    private static BetterApiClient.TimeSlot slot(String start, boolean bookable) {
        return new BetterApiClient.TimeSlot(
            new BetterApiClient.TimeFormat(null, start),
            new BetterApiClient.TimeFormat(null, start),
            "40min", null, "ck-" + start, 0L, null,
            bookable ? new BetterApiClient.ActionToShow("BOOK", null) : null,
            "badminton", "2026-08-01", "venue", "Multiple",
            bookable ? 4 : 0, "Badminton", false);
    }

    @Test
    void selectCandidateSlots_0900Bookable_returnsIt() {
        Map<String, BetterApiClient.TimeSlot> slots = new LinkedHashMap<>();
        slots.put("09:00", slot("09:00", true));

        List<BetterApiClient.TimeSlot> candidates = strategy.selectCandidateSlots(slots);

        assertEquals(1, candidates.size());
        assertEquals("09:00", candidates.get(0).starts_at().format_24_hour());
    }

    @Test
    void selectCandidateSlots_0900Full_returnsEmptyList() {
        Map<String, BetterApiClient.TimeSlot> slots = new LinkedHashMap<>();
        slots.put("09:00", slot("09:00", false));

        assertTrue(strategy.selectCandidateSlots(slots).isEmpty());
    }

    @Test
    void targetDate_always_isASaturday() {
        assertEquals(DayOfWeek.SATURDAY, strategy.targetDate().getDayOfWeek());
    }
}
