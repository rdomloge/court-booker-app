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
public class TuesdayEve1940BookingStrategy implements BookingStrategy {

    private static final List<String> TIME_PRIORITY = List.of("19:40", "20:20", "19:00", "21:00");

    @Override
    public String getName() {
        return "Tuesday eve 1940";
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
