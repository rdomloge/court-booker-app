package domloge.courtbooker;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

public interface BookingStrategy {

    /** All booking-calendar calculations and schedule displays use this zone. */
    ZoneId BOOKING_ZONE = ZoneId.of("Europe/London");

    String getName();

    LocalDate targetDate();

    /**
     * Returns every currently bookable acceptable time in priority order.
     *
     * <p>This is a candidate list, not a booking list: the flow attempts candidates in
     * order and books at most one slot per run. An empty list means no desired time is
     * currently bookable, which during the opening window simply means "not yet".</p>
     */
    List<BetterApiClient.TimeSlot> selectCandidateSlots(Map<String, BetterApiClient.TimeSlot> slotsByTime);

    static BetterApiClient.TimeSlot getBookableSlot(Map<String, BetterApiClient.TimeSlot> slotsByTime, String time) {
        BetterApiClient.TimeSlot slot = slotsByTime.get(time);
        return isBookableSlot(slot) ? slot : null;
    }

    /** Null-safe bookability predicate shared by candidate selection and duplicate merging. */
    static boolean isBookableSlot(BetterApiClient.TimeSlot slot) {
        return slot != null
                && slot.action_to_show() != null
                && "BOOK".equals(slot.action_to_show().status())
                && slot.spaces() > 0;
    }
}
