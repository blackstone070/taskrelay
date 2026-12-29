package com.taskrelay.api.dto;

import com.taskrelay.job.JobType;
import com.taskrelay.job.ScheduleType;

import java.time.Instant;
import java.util.Map;

/** What the API returns for a job. A separate record so the entity's shape can change without breaking clients. */
public record JobResponse(
        Long id,
        String name,
        JobType type,
        Map<String, Object> payload,
        ScheduleType scheduleType,
        Instant runAt,
        String cronExpression,
        String timeZone,
        Instant nextFireAt,
        int maxAttempts,
        boolean paused,
        Instant createdAt,
        Instant updatedAt
) {
}
