package domloge.courtbooker;

import org.springframework.stereotype.Component;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Map;

import static domloge.courtbooker.BookingStrategy.getBookableSlot;

@Component
public class TuesdayEveningBookingStrategy implements BookingStrategy {

    @Override
    public String getName() {
        return "Tuesday Evening Badminton";
    }

    @Override
    public LocalDate targetDate() {
        return LocalDate.now().with(TemporalAdjusters.next(DayOfWeek.TUESDAY));
    }

    @Override
    public List<BetterApiClient.TimeSlot> selectSlots(Map<String, BetterApiClient.TimeSlot> slotsByTime) {
        for (String time : List.of("19:00", "19:40", "20:20", "21:00")) {
            BetterApiClient.TimeSlot slot = getBookableSlot(slotsByTime, time);
            if (slot != null) {
                return List.of(slot);
            }
        }
        return List.of();
    }
}
