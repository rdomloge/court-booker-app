package domloge.courtbooker;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

public class ScheduleTest {

    private static final String ID = "test-id";
    private static final String STRATEGY = "TuesdayEvening";
    private static final String CRON = "0 59 21 * * TUE";
    private static final LocalDateTime CREATED = LocalDateTime.of(2024, 1, 1, 10, 0);
    private static final LocalDateTime LAST_RUN = LocalDateTime.of(2024, 1, 2, 21, 59);

    private Schedule createSchedule() {
        return new Schedule(ID, STRATEGY, CRON, true, CREATED, LAST_RUN);
    }

    private Schedule createSchedule(boolean enabled, LocalDateTime lastRunAt) {
        return new Schedule(ID, STRATEGY, CRON, enabled, CREATED, lastRunAt);
    }

    @Test
    void constructor_allFields_setCorrectly() {
        Schedule schedule = createSchedule();

        assertEquals(ID, schedule.getId());
        assertEquals(STRATEGY, schedule.getStrategyName());
        assertEquals(CRON, schedule.getCronExpression());
        assertTrue(schedule.isEnabled());
        assertEquals(CREATED, schedule.getCreatedAt());
        assertEquals(LAST_RUN, schedule.getLastRunAt());
    }

    @Test
    void constructor_disabledWithNullLastRun_allFields_setCorrectly() {
        Schedule schedule = createSchedule(false, null);

        assertEquals(ID, schedule.getId());
        assertFalse(schedule.isEnabled());
        assertNull(schedule.getLastRunAt());
    }

    @Test
    void withEnabled_true_fromFalse_returnsNewInstanceWithEnabledTrue() {
        Schedule original = createSchedule(false, null);

        Schedule updated = original.withEnabled(true);

        assertNotSame(original, updated);
        assertTrue(updated.isEnabled());
        assertEquals(ID, updated.getId());
        assertEquals(STRATEGY, updated.getStrategyName());
        assertEquals(CRON, updated.getCronExpression());
        assertEquals(CREATED, updated.getCreatedAt());
        assertNull(updated.getLastRunAt());
    }

    @Test
    void withEnabled_false_fromTrue_returnsNewInstanceWithEnabledFalse() {
        Schedule original = createSchedule();

        Schedule updated = original.withEnabled(false);

        assertNotSame(original, updated);
        assertFalse(updated.isEnabled());
        assertEquals(ID, updated.getId());
        assertEquals(LAST_RUN, updated.getLastRunAt());
    }

    @Test
    void withEnabled_originalUnchanged() {
        Schedule original = createSchedule(false, null);

        Schedule updated = original.withEnabled(true);

        assertFalse(original.isEnabled());
        assertTrue(updated.isEnabled());
    }

    @Test
    void withLastRunAt_nonNull_returnsNewInstanceWithUpdatedLastRunAt() {
        LocalDateTime newLastRun = LocalDateTime.of(2024, 2, 1, 21, 59);
        Schedule original = createSchedule(true, null);

        Schedule updated = original.withLastRunAt(newLastRun);

        assertNotSame(original, updated);
        assertEquals(newLastRun, updated.getLastRunAt());
        assertEquals(ID, updated.getId());
        assertTrue(updated.isEnabled());
        assertEquals(CREATED, updated.getCreatedAt());
    }

    @Test
    void withLastRunAt_null_preservesNullLastRunAt() {
        Schedule original = createSchedule(true, LAST_RUN);

        Schedule updated = original.withLastRunAt(null);

        assertNotSame(original, updated);
        assertNull(updated.getLastRunAt());
        assertEquals(ID, updated.getId());
        assertTrue(updated.isEnabled());
    }

    @Test
    void withLastRunAt_originalUnchanged() {
        LocalDateTime newLastRun = LocalDateTime.of(2024, 2, 1, 21, 59);
        Schedule original = createSchedule(true, LAST_RUN);

        Schedule updated = original.withLastRunAt(newLastRun);

        assertEquals(LAST_RUN, original.getLastRunAt());
        assertEquals(newLastRun, updated.getLastRunAt());
    }

    @Test
    void withEnabled_preservesAllFieldsExceptEnabled() {
        Schedule original = createSchedule(false, null);

        Schedule updated = original.withEnabled(true);

        assertEquals(ID, updated.getId());
        assertEquals(STRATEGY, updated.getStrategyName());
        assertEquals(CRON, updated.getCronExpression());
        assertEquals(CREATED, updated.getCreatedAt());
        assertNull(updated.getLastRunAt());
    }

    @Test
    void withLastRunAt_preservesAllFieldsExceptLastRunAt() {
        LocalDateTime newLastRun = LocalDateTime.of(2024, 2, 1, 21, 59);
        Schedule original = createSchedule(false, null);

        Schedule updated = original.withLastRunAt(newLastRun);

        assertEquals(ID, updated.getId());
        assertEquals(STRATEGY, updated.getStrategyName());
        assertEquals(CRON, updated.getCronExpression());
        assertFalse(updated.isEnabled());
        assertEquals(CREATED, updated.getCreatedAt());
    }
}
