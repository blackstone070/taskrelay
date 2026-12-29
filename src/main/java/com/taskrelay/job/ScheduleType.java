package com.taskrelay.job;

public enum ScheduleType {
    /** Runs once at {@code runAt}. */
    ONE_TIME,
    /** Runs on a cron expression in the job's own time zone (Stage 4). */
    CRON
}
