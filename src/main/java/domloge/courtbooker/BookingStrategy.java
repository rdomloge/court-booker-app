package domloge.courtbooker;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

public interface BookingStrategy {
    String getName();
    LocalDate targetDate();
    List<BetterApiClient.TimeSlot> selectSlots(Map<String, BetterApiClient.TimeSlot> slotsByTime);

    static BetterApiClient.TimeSlot getBookableSlot(Map<String, BetterApiClient.TimeSlot> slotsByTime, String time) {
        BetterApiClient.TimeSlot slot = slotsByTime.get(time);
        if (slot != null
                && slot.action_to_show() != null
                && "BOOK".equals(slot.action_to_show().status())
                && slot.spaces() > 0) {
            return slot;
        }
        return null;
    }
}
