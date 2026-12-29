package com.taskrelay.api.dto;

import com.taskrelay.job.JobRun;
import com.taskrelay.job.RunStatus;

import java.time.Instant;

public record RunResponse(
        Long id,
        Long jobId,
        Instant scheduledTime,
        Instant runAt,
        RunStatus status,
        int attempt,
        String idempotencyKey,
        String workerId,
        long claimNumber,
        Instant leaseUntil,
        String lastError,
        Instant updatedAt
) {

    public static RunResponse from(JobRun run) {
        return new RunResponse(run.getId(), run.getJobId(), run.getScheduledTime(), run.getRunAt(),
                run.getStatus(), run.getAttempt(), run.getIdempotencyKey(), run.getWorkerId(),
                run.getClaimNumber(), run.getLeaseUntil(), run.getLastError(), run.getUpdatedAt());
    }
}
