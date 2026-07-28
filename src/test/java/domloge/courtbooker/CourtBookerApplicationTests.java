package domloge.courtbooker;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

@SpringBootTest
@TestPropertySource(properties = {
    "USER_NAME=testuser",
    "PASSWORD=testpass"
})
class CourtBookerApplicationTests {

    @Value("${booking.confirm}")
    private boolean confirmBooking;

    @Value("${booking.opening.poll-interval}")
    private Duration pollInterval;

    @Value("${booking.opening.retry-window}")
    private Duration retryWindow;

    @Test
    void contextLoads() {
    }

    @Test
    void bookingConfirm_sourceControlledDefault_isFalse() {
        assertFalse(confirmBooking, "live booking must be an explicit deployment decision");
    }

    @Test
    void openingTimingDefaults_bindAs500msAnd2m() {
        assertEquals(Duration.ofMillis(500), pollInterval);
        assertEquals(Duration.ofMinutes(2), retryWindow);
    }
}
