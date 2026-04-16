package domloge.courtbooker;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Map;

@Component
public class SaturdayMorningBookingStrategy implements BookingStrategy {

    @Value("${booking.venue:basingstoke-sports-centre}")
    private String venue;

    @Value("${booking.activity:badminton-40min}")
    private String activity;

    @Override
    public String getName() {
        return "Saturday Morning Badminton";
    }

    @Override
    public LocalDate targetDate() {
        return LocalDate.now().with(TemporalAdjusters.next(DayOfWeek.SATURDAY));
    }

    @Override
    public List<BetterApiClient.TimeSlot> selectSlots(Map<String, BetterApiClient.TimeSlot> slotsByTime) {
        BetterApiClient.TimeSlot slot = BookingStrategy.getBookableSlot(slotsByTime, "09:00");
        return slot != null ? List.of(slot) : List.of();
    }
}
