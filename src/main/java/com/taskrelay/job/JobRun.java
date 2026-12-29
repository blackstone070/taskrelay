package com.taskrelay.job;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * One EXECUTION of a job for one scheduled time.
 * The claim columns (workerId, claimNumber, leaseUntil) are filled in by workers from Stage 2 on.
 */
@Entity
@Table(name = "job_runs")
public class JobRun {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Plain id instead of a @ManyToOne: workers only need the id, and it avoids lazy-loading surprises. */
    @Column(name = "job_id", nullable = false)
    private Long jobId;

    @Column(name = "scheduled_time", nullable = false)
    private Instant scheduledTime;

    @Column(name = "run_at", nullable = false)
    private Instant runAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private RunStatus status;

    @Column(nullable = false)
    private int attempt;

    @Column(name = "idempotency_key", nullable = false, length = 100)
    private String idempotencyKey;

    @Column(name = "worker_id", length = 100)
    private String workerId;

    @Column(name = "claim_number", nullable = false)
    private long claimNumber;

    @Column(name = "lease_until")
    private Instant leaseUntil;

    @Column(name = "last_error", columnDefinition = "text")
    private String lastError;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected JobRun() {
    }

    /** Creates the run for one (job, scheduled time) slot, ready to be picked up at {@code scheduledTime}. */
    public static JobRun scheduled(Long jobId, Instant scheduledTime, Instant now) {
        JobRun run = new JobRun();
        run.jobId = jobId;
        run.scheduledTime = scheduledTime;
        run.runAt = scheduledTime;
        run.status = RunStatus.SCHEDULED;
        run.attempt = 0;
        run.idempotencyKey = idempotencyKeyFor(jobId, scheduledTime);
        run.claimNumber = 0;
        run.createdAt = now;
        run.updatedAt = now;
        return run;
    }

    /**
     * Rule 7: the key depends only on (job, slot), so it is the same on every retry and every worker.
     * A handler (e.g. the HTTP target) can use it to ignore a repeated delivery.
     */
    public static String idempotencyKeyFor(Long jobId, Instant scheduledTime) {
        return "job-" + jobId + "-" + scheduledTime.toEpochMilli();
    }

    public Long getId() { return id; }
    public Long getJobId() { return jobId; }
    public Instant getScheduledTime() { return scheduledTime; }
    public Instant getRunAt() { return runAt; }
    public RunStatus getStatus() { return status; }
    public int getAttempt() { return attempt; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public String getWorkerId() { return workerId; }
    public long getClaimNumber() { return claimNumber; }
    public Instant getLeaseUntil() { return leaseUntil; }
    public String getLastError() { return lastError; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
