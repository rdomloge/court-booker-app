package domloge.courtbooker;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.TimeZone;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

public class ScheduleControllerTest {

    @Test
    void nextRun_jvmDefaultZoneIsNotLondon_returnsLondonTimeWithZone() {
        TimeZone original = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"));
            ScheduleController controller = new ScheduleController(mock(ScheduleService.class));

            Map<String, Object> result = controller.nextRun("0 59 21 * * TUE");

            assertEquals(true, result.get("valid"));
            String nextRun = (String) result.get("nextRun");
            assertNotNull(nextRun);
            assertTrue(nextRun.endsWith("Europe/London"), "preview must carry an explicit zone: " + nextRun);
            assertTrue(nextRun.contains("21:59:00"), "preview must be the London wall-clock time: " + nextRun);
        } finally {
            TimeZone.setDefault(original);
        }
    }

    @Test
    void nextRun_invalidCronExpression_returnsError() {
        ScheduleController controller = new ScheduleController(mock(ScheduleService.class));

        Map<String, Object> result = controller.nextRun("not a cron");

        assertEquals(false, result.get("valid"));
        assertNotNull(result.get("error"));
    }
}
