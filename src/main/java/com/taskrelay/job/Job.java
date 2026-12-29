package com.taskrelay.job;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;

/**
 * A job DEFINITION: what to do and when. It never stores the result of an execution;
 * each execution is a separate {@link JobRun} row (rule 1).
 */
@Entity
@Table(name = "jobs")
public class Job {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 200)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private JobType type;

    /** Handler settings as raw JSON text, stored in a JSONB column. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private String payload;

    @Enumerated(EnumType.STRING)
    @Column(name = "schedule_type", nullable = false, length = 16)
    private ScheduleType scheduleType;

    @Column(name = "run_at")
    private Instant runAt;

    @Column(name = "cron_expression", length = 120)
    private String cronExpression;

    @Column(name = "time_zone", length = 64)
    private String timeZone;

    @Column(name = "max_attempts", nullable = false)
    private int maxAttempts;

    @Column(nullable = false)
    private boolean paused;

    /** CRON jobs only: next fire time (UTC) not yet turned into a job_run. Maintained by CronPlanner. */
    @Column(name = "next_fire_at")
    private Instant nextFireAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** JPA needs a no-argument constructor; protected so our own code can't call it by mistake. */
    protected Job() {
    }

    public Job(String name, JobType type, String payload, ScheduleType scheduleType,
               Instant runAt, String cronExpression, String timeZone, int maxAttempts, Instant now) {
        this.name = name;
        this.type = type;
        this.payload = payload;
        this.scheduleType = scheduleType;
        this.runAt = runAt;
        this.cronExpression = cronExpression;
        this.timeZone = timeZone;
        this.maxAttempts = maxAttempts;
        this.paused = false;
        this.createdAt = now;
        this.updatedAt = now;
    }

    /** Stops new runs from being claimed (and, for cron, from being planned). Calling it twice is harmless. */
    public void pause(Instant now) {
        this.paused = true;
        this.updatedAt = now;
    }

    /**
     * Allows runs again. For cron jobs the caller passes the next fire time after "now",
     * so fire times missed while paused are skipped instead of all running at once.
     */
    public void resume(Instant now, Instant nextFireAtAfterResume) {
        this.paused = false;
        if (scheduleType == ScheduleType.CRON) {
            this.nextFireAt = nextFireAtAfterResume;
        }
        this.updatedAt = now;
    }

    public void setNextFireAt(Instant nextFireAt) {
        this.nextFireAt = nextFireAt;
    }

    public Instant getNextFireAt() { return nextFireAt; }
    public Long getId() { return id; }
    public String getName() { return name; }
    public JobType getType() { return type; }
    public String getPayload() { return payload; }
    public ScheduleType getScheduleType() { return scheduleType; }
    public Instant getRunAt() { return runAt; }
    public String getCronExpression() { return cronExpression; }
    public String getTimeZone() { return timeZone; }
    public int getMaxAttempts() { return maxAttempts; }
    public boolean isPaused() { return paused; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
