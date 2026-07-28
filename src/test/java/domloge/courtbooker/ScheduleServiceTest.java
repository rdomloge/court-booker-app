package domloge.courtbooker;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.scheduling.support.SimpleTriggerContext;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Path;
import java.time.Instant;
import java.util.TimeZone;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

public class ScheduleServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void observedCronTrigger_scheduleFires_recordsExpectedAndActualInstants() {
        CronTrigger cron = new CronTrigger("0 59 21 * * TUE",
            TimeZone.getTimeZone(BookingStrategy.BOOKING_ZONE));
        ScheduleService.ObservedCronTrigger trigger = new ScheduleService.ObservedCronTrigger(cron);

        assertNull(trigger.expectedExecution(), "no expectation before the scheduler asks");

        Instant next = trigger.nextExecution(new SimpleTriggerContext());

        assertNotNull(next);
        assertEquals(next, trigger.expectedExecution(),
            "the callback must be able to read the expected instant the scheduler computed");
        assertEquals(0, ScheduleService.callbackDelayMillis(next, next));
        assertEquals(0, ScheduleService.callbackDelayMillis(next, next.minusSeconds(1)),
            "delay is never negative");
        assertEquals(1500, ScheduleService.callbackDelayMillis(next, next.plusMillis(1500)));
    }

    @Test
    void runSchedule_expectedExecutionMissing_doesNotFailBooking() {
        BookingController controller = mock(BookingController.class);
        when(controller.executeRunSync(any())).thenReturn(new RunLog());
        TaskScheduler scheduler = mock(TaskScheduler.class);
        ScheduleService service = new ScheduleService(controller, scheduler,
            tempDir.resolve("schedules.json").toString());

        assertDoesNotThrow(() ->
            ReflectionTestUtils.invokeMethod(service, "runSchedule", "sched-1", "Test Strategy", null));

        verify(controller).executeRunSync("Test Strategy");
    }
}
