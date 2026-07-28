package domloge.courtbooker;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.Trigger;
import org.springframework.scheduling.TriggerContext;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicReference;

@Service
public class ScheduleService {

    private static final Logger logger = LoggerFactory.getLogger(ScheduleService.class);
    private static final int MAX_HISTORY = 10;

    private final BookingController bookingController;
    private final ObjectMapper objectMapper;
    private final String filePath;
    private final String historyFilePath;
    private final TaskScheduler taskScheduler;

    private final Map<String, Schedule> schedules = new LinkedHashMap<>();
    private final Map<String, ScheduledFuture<?>> scheduledFutures = new ConcurrentHashMap<>();
    private final Map<String, LinkedList<RunHistoryEntry>> runHistory = new ConcurrentHashMap<>();

    public record RunHistoryEntry(LocalDateTime timestamp, RunLog.Status status, List<String> lines) {}

    @Autowired
    public ScheduleService(BookingController bookingController,
                           @Value("${schedules.file.path:schedules.json}") String filePath) {
        this(bookingController, createDefaultScheduler(), filePath);
    }

    ScheduleService(BookingController bookingController, TaskScheduler taskScheduler, String filePath) {
        this.bookingController = bookingController;
        this.filePath = filePath;
        this.historyFilePath = filePath.replace(".json", "-history.json");
        this.objectMapper = new ObjectMapper();
        this.objectMapper.registerModule(new JavaTimeModule());
        this.taskScheduler = taskScheduler;
    }

    private static TaskScheduler createDefaultScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(4);
        scheduler.setThreadNamePrefix("schedule-");
        scheduler.initialize();
        return scheduler;
    }

    @PostConstruct
    public void init() {
        loadFromFile();
        loadHistoryFromFile();
        synchronized (schedules) {
            for (Schedule schedule : schedules.values()) {
                if (schedule.isEnabled()) {
                    registerTask(schedule);
                }
            }
        }
        logger.info("Loaded {} schedule(s) from {}", schedules.size(), filePath);
    }

    @PreDestroy
    public void shutdown() {
        scheduledFutures.values().forEach(f -> f.cancel(false));
        if (taskScheduler instanceof ThreadPoolTaskScheduler tps) {
            tps.shutdown();
        }
    }

    public synchronized List<Schedule> getAll() {
        return new ArrayList<>(schedules.values());
    }

    public synchronized Schedule create(String strategyName, String cronExpression) {
        Schedule schedule = new Schedule(
                UUID.randomUUID().toString(),
                strategyName,
                cronExpression,
                true,
                LocalDateTime.now(),
                null
        );
        schedules.put(schedule.getId(), schedule);
        saveToFile();
        registerTask(schedule);
        return schedule;
    }

    public synchronized Schedule toggleEnabled(String id) {
        Schedule schedule = schedules.get(id);
        if (schedule == null) {
            throw new IllegalArgumentException("Schedule not found: " + id);
        }
        Schedule updated = schedule.withEnabled(!schedule.isEnabled());
        schedules.put(id, updated);
        saveToFile();

        if (updated.isEnabled()) {
            registerTask(updated);
        } else {
            unregisterTask(id);
        }
        return updated;
    }

    public synchronized void delete(String id) {
        schedules.remove(id);
        saveToFile();
        unregisterTask(id);
    }

    private void registerTask(Schedule schedule) {
        unregisterTask(schedule.getId());
        try {
            CronTrigger cronTrigger = new CronTrigger(schedule.getCronExpression(),
                    TimeZone.getTimeZone(BookingStrategy.BOOKING_ZONE));
            ObservedCronTrigger trigger = new ObservedCronTrigger(cronTrigger);
            ScheduledFuture<?> future = taskScheduler.schedule(
                    () -> runSchedule(schedule.getId(), schedule.getStrategyName(), trigger.expectedExecution()),
                    trigger
            );
            scheduledFutures.put(schedule.getId(), future);
            logger.info("Registered schedule {} [{}] cron={}", schedule.getId(), schedule.getStrategyName(), schedule.getCronExpression());
        } catch (IllegalArgumentException e) {
            logger.error("Invalid cron expression for schedule {}: {}", schedule.getId(), e.getMessage());
        }
    }

    /**
     * Wraps a {@link CronTrigger} and records each computed execution instant so the task
     * callback can measure scheduler delay. The callback reads the expected instant at
     * entry, before the scheduler computes the following execution.
     */
    static class ObservedCronTrigger implements Trigger {

        private final CronTrigger delegate;
        private final AtomicReference<Instant> expectedExecution = new AtomicReference<>();

        ObservedCronTrigger(CronTrigger delegate) {
            this.delegate = delegate;
        }

        @Override
        public Instant nextExecution(TriggerContext context) {
            Instant next = delegate.nextExecution(context);
            expectedExecution.set(next);
            return next;
        }

        Instant expectedExecution() {
            return expectedExecution.get();
        }
    }

    /** Non-negative callback delay; scheduler callbacks cannot meaningfully fire early. */
    static long callbackDelayMillis(Instant expected, Instant actual) {
        return Math.max(0, Duration.between(expected, actual).toMillis());
    }

    private void unregisterTask(String id) {
        ScheduledFuture<?> future = scheduledFutures.remove(id);
        if (future != null) {
            future.cancel(false);
        }
    }

    private void runSchedule(String scheduleId, String strategyName, Instant expectedExecution) {
        Instant actual = Instant.now();
        if (expectedExecution != null) {
            logger.info("Schedule {} [{}] firing: expectedUtc={} actualUtc={} schedulerDelayMs={}",
                    scheduleId, strategyName, expectedExecution, actual,
                    callbackDelayMillis(expectedExecution, actual));
        } else {
            logger.info("Schedule {} [{}] firing: actualUtc={} schedulerDelayMs=unknown",
                    scheduleId, strategyName, actual);
        }
        try {
            RunLog log = bookingController.executeRunSync(strategyName);
            addHistoryEntry(scheduleId, log);
            synchronized (this) {
                Schedule schedule = schedules.get(scheduleId);
                if (schedule != null) {
                    schedules.put(scheduleId, schedule.withLastRunAt(LocalDateTime.now()));
                    saveToFile();
                }
            }
        } catch (Exception e) {
            logger.error("Scheduled run failed for {}: {}", scheduleId, e.getMessage(), e);
        }
    }

    private void addHistoryEntry(String scheduleId, RunLog log) {
        LinkedList<RunHistoryEntry> entries = runHistory.computeIfAbsent(scheduleId, k -> new LinkedList<>());
        synchronized (entries) {
            entries.addFirst(new RunHistoryEntry(LocalDateTime.now(), log.getStatus(), log.getLines()));
            while (entries.size() > MAX_HISTORY) {
                entries.removeLast();
            }
        }
        saveHistoryToFile();
    }

    public List<RunHistoryEntry> getHistory(String scheduleId) {
        LinkedList<RunHistoryEntry> entries = runHistory.get(scheduleId);
        if (entries == null) {
            return List.of();
        }
        synchronized (entries) {
            return List.copyOf(entries);
        }
    }

    private void loadFromFile() {
        File file = new File(filePath);
        if (!file.exists()) {
            return;
        }
        try {
            List<Schedule> loaded = objectMapper.readValue(file, new TypeReference<List<Schedule>>() {});
            synchronized (schedules) {
                for (Schedule s : loaded) {
                    schedules.put(s.getId(), s);
                }
            }
        } catch (IOException e) {
            logger.error("Failed to load schedules from {}: {}", filePath, e.getMessage());
        }
    }

    private void saveToFile() {
        try {
            objectMapper.writerWithDefaultPrettyPrinter()
                    .writeValue(new File(filePath), new ArrayList<>(schedules.values()));
        } catch (IOException e) {
            logger.error("Failed to save schedules to {}: {}", filePath, e.getMessage());
        }
    }

    private void loadHistoryFromFile() {
        File file = new File(historyFilePath);
        if (!file.exists()) {
            return;
        }
        try {
            Map<String, List<RunHistoryEntry>> loaded = objectMapper.readValue(file,
                    new TypeReference<Map<String, List<RunHistoryEntry>>>() {});
            for (Map.Entry<String, List<RunHistoryEntry>> entry : loaded.entrySet()) {
                LinkedList<RunHistoryEntry> list = new LinkedList<>(entry.getValue());
                while (list.size() > MAX_HISTORY) {
                    list.removeLast();
                }
                runHistory.put(entry.getKey(), list);
            }
            logger.info("Loaded run history for {} schedule(s) from {}", loaded.size(), historyFilePath);
        } catch (IOException e) {
            logger.error("Failed to load history from {}: {}", historyFilePath, e.getMessage());
        }
    }

    private void saveHistoryToFile() {
        try {
            objectMapper.writerWithDefaultPrettyPrinter()
                    .writeValue(new File(historyFilePath), runHistory);
        } catch (IOException e) {
            logger.error("Failed to save history to {}: {}", historyFilePath, e.getMessage());
        }
    }
}
