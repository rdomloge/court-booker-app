package domloge.courtbooker;

import org.springframework.scheduling.support.CronExpression;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/schedules")
public class ScheduleController {

    private final ScheduleService scheduleService;

    public ScheduleController(ScheduleService scheduleService) {
        this.scheduleService = scheduleService;
    }

    @GetMapping
    public List<Schedule> list() {
        return scheduleService.getAll();
    }

    @PostMapping
    public Schedule create(@RequestBody CreateScheduleRequest request) {
        return scheduleService.create(request.strategyName(), request.cronExpression());
    }

    @PatchMapping("/{id}/toggle")
    public Schedule toggle(@PathVariable String id) {
        return scheduleService.toggleEnabled(id);
    }

    @DeleteMapping("/{id}")
    public void delete(@PathVariable String id) {
        scheduleService.delete(id);
    }

    @GetMapping("/{id}/history")
    public List<ScheduleService.RunHistoryEntry> history(@PathVariable String id) {
        return scheduleService.getHistory(id);
    }

    @GetMapping("/next-run")
    public Map<String, Object> nextRun(@RequestParam("cron") String cron) {
        try {
            CronExpression expr = CronExpression.parse(cron);
            LocalDateTime next = expr.next(LocalDateTime.now());
            if (next == null) {
                return Map.of("valid", false, "error", "No upcoming execution");
            }
            return Map.of("valid", true, "nextRun", next.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        } catch (IllegalArgumentException e) {
            return Map.of("valid", false, "error", e.getMessage());
        }
    }

    public record CreateScheduleRequest(String strategyName, String cronExpression) {}
}
