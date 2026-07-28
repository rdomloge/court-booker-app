package domloge.courtbooker;

import org.springframework.stereotype.Component;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static domloge.courtbooker.BookingStrategy.getBookableSlot;

@Component
public class TuesdayEveningBookingStrategy implements BookingStrategy {

    private static final List<String> TIME_PRIORITY = List.of("19:00", "19:40", "20:20", "21:00");

    @Override
    public String getName() {
        return "Tuesday Evening Badminton";
    }

    @Override
    public LocalDate targetDate() {
        return LocalDate.now(BOOKING_ZONE).with(TemporalAdjusters.next(DayOfWeek.TUESDAY));
    }

    @Override
    public List<BetterApiClient.TimeSlot> selectCandidateSlots(Map<String, BetterApiClient.TimeSlot> slotsByTime) {
        List<BetterApiClient.TimeSlot> candidates = new ArrayList<>();
        for (String time : TIME_PRIORITY) {
            BetterApiClient.TimeSlot slot = getBookableSlot(slotsByTime, time);
            if (slot != null) {
                candidates.add(slot);
            }
        }
        return candidates;
    }
}
