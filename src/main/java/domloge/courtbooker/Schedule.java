package domloge.courtbooker;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.LocalDateTime;

public class Schedule {

    private final String id;
    private final String strategyName;
    private final String cronExpression;
    private final boolean enabled;
    private final LocalDateTime createdAt;
    private final LocalDateTime lastRunAt;

    @JsonCreator
    public Schedule(
            @JsonProperty("id") String id,
            @JsonProperty("strategyName") String strategyName,
            @JsonProperty("cronExpression") String cronExpression,
            @JsonProperty("enabled") boolean enabled,
            @JsonProperty("createdAt") LocalDateTime createdAt,
            @JsonProperty("lastRunAt") LocalDateTime lastRunAt) {
        this.id = id;
        this.strategyName = strategyName;
        this.cronExpression = cronExpression;
        this.enabled = enabled;
        this.createdAt = createdAt;
        this.lastRunAt = lastRunAt;
    }

    public String getId() { return id; }
    public String getStrategyName() { return strategyName; }
    public String getCronExpression() { return cronExpression; }
    public boolean isEnabled() { return enabled; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public LocalDateTime getLastRunAt() { return lastRunAt; }

    public Schedule withEnabled(boolean enabled) {
        return new Schedule(id, strategyName, cronExpression, enabled, createdAt, lastRunAt);
    }

    public Schedule withLastRunAt(LocalDateTime lastRunAt) {
        return new Schedule(id, strategyName, cronExpression, enabled, createdAt, lastRunAt);
    }
}
