package com.taskrelay.worker;

import com.taskrelay.job.JobType;

import java.time.Instant;

/**
 * Everything a worker needs to execute one run, read in the same statement that claimed it.
 * (workerId, claimNumber) is the "ticket": results are only saved if the row still carries this ticket (rule 5).
 */
public record ClaimedRun(
        long runId,
        long jobId,
        String workerId,
        long claimNumber,
        int attempt,
        String idempotencyKey,
        Instant scheduledTime,
        JobType type,
        String payload,
        int maxAttempts
) {
}
