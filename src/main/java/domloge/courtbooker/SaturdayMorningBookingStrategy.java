package domloge.courtbooker;

import org.springframework.stereotype.Component;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Map;

@Component
public class SaturdayMorningBookingStrategy implements BookingStrategy {

    @Override
    public String getName() {
        return "Saturday Morning Badminton";
    }

    @Override
    public LocalDate targetDate() {
        return LocalDate.now(BOOKING_ZONE).with(TemporalAdjusters.next(DayOfWeek.SATURDAY));
    }

    @Override
    public List<BetterApiClient.TimeSlot> selectCandidateSlots(Map<String, BetterApiClient.TimeSlot> slotsByTime) {
        BetterApiClient.TimeSlot slot = BookingStrategy.getBookableSlot(slotsByTime, "09:00");
        return slot != null ? List.of(slot) : List.of();
    }
}
