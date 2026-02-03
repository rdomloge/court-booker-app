package domloge.courtbooker;

import java.util.List;

public interface BookingStrategy {
    List<BookingResult> execute(BetterApiClient client, boolean confirm, RunLog log);
}
