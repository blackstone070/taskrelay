package com.taskrelay.api.dto;

import com.taskrelay.job.JobType;
import com.taskrelay.job.ScheduleType;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.Map;

/**
 * Body of POST /api/jobs. Spring turns the JSON into this record, then runs the
 * annotations below because the controller marks the parameter with @Valid.
 */
public record CreateJobRequest(
        @NotBlank @Size(max = 200) String name,
        @NotNull JobType type,
        Map<String, Object> payload,
        @NotNull ScheduleType scheduleType,
        Instant runAt,
        @Size(max = 120) String cronExpression,
        @Size(max = 64) String timeZone,
        @Min(1) @Max(20) Integer maxAttempts
) {

    public static final int DEFAULT_MAX_ATTEMPTS = 3;

    public int maxAttemptsOrDefault() {
        return maxAttempts != null ? maxAttempts : DEFAULT_MAX_ATTEMPTS;
    }

    public Map<String, Object> payloadOrEmpty() {
        return payload != null ? payload : Map.of();
    }

    /**
     * Cross-field rule. Bean Validation treats this "isXxx" method like a property called
     * "scheduleValid" and reports a field error on it when it returns false.
     */
    @AssertTrue(message = "ONE_TIME jobs need runAt and no cronExpression; CRON jobs need cronExpression and timeZone")
    public boolean isScheduleValid() {
        if (scheduleType == null) {
            return true; // @NotNull on scheduleType already reports this; don't report it twice
        }
        return switch (scheduleType) {
            case ONE_TIME -> runAt != null && cronExpression == null;
            case CRON -> cronExpression != null && !cronExpression.isBlank()
                    && timeZone != null && !timeZone.isBlank();
        };
    }
}
