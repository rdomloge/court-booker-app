package domloge.courtbooker;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class BookingStrategyTest {

    private static BetterApiClient.TimeSlot slot(boolean bookable, int spaces) {
        BetterApiClient.ActionToShow action = bookable ? new BetterApiClient.ActionToShow("BOOK", null) : new BetterApiClient.ActionToShow("WAITLIST", null);
        return new BetterApiClient.TimeSlot(
            new BetterApiClient.TimeFormat(null, "19:00"),
            new BetterApiClient.TimeFormat(null, "19:40"),
            "40min", null, "ck", 0L, null,
            action,
            "badminton", "2026-08-04", "venue", "Multiple",
            spaces, "Badminton", false);
    }

    @Test
    void isBookableSlot_nullSlot_returnsFalse() {
        assertFalse(BookingStrategy.isBookableSlot(null));
    }

    @Test
    void isBookableSlot_actionNull_returnsFalse() {
        BetterApiClient.TimeSlot s = new BetterApiClient.TimeSlot(
            new BetterApiClient.TimeFormat(null, "19:00"),
            new BetterApiClient.TimeFormat(null, "19:40"),
            "40min", null, "ck", 0L, null,
            null,
            "badminton", "2026-08-04", "venue", "Multiple",
            4, "Badminton", false);
        assertFalse(BookingStrategy.isBookableSlot(s));
    }

    @Test
    void isBookableSlot_statusNotBook_returnsFalse() {
        BetterApiClient.TimeSlot s = slot(false, 4);
        assertFalse(BookingStrategy.isBookableSlot(s));
    }

    @Test
    void isBookableSlot_spacesZero_returnsFalse() {
        BetterApiClient.TimeSlot s = slot(true, 0);
        assertFalse(BookingStrategy.isBookableSlot(s));
    }

    @Test
    void isBookableSlot_bookableWithSpaces_returnsTrue() {
        BetterApiClient.TimeSlot s = slot(true, 1);
        assertTrue(BookingStrategy.isBookableSlot(s));
    }

    @Test
    void getBookableSlot_missingTime_returnsNull() {
        Map<String, BetterApiClient.TimeSlot> map = new HashMap<>();
        assertNull(BookingStrategy.getBookableSlot(map, "19:00"));
    }

    @Test
    void getBookableSlot_timePresentButNotBookable_returnsNull() {
        Map<String, BetterApiClient.TimeSlot> map = new HashMap<>();
        map.put("19:00", slot(false, 4));
        assertNull(BookingStrategy.getBookableSlot(map, "19:00"));
    }

    @Test
    void getBookableSlot_timePresentAndBookable_returnsSlot() {
        Map<String, BetterApiClient.TimeSlot> map = new HashMap<>();
        BetterApiClient.TimeSlot s = slot(true, 2);
        map.put("19:00", s);
        assertSame(s, BookingStrategy.getBookableSlot(map, "19:00"));
    }
}
