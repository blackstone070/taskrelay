package com.taskrelay.job;

import org.springframework.scheduling.support.CronExpression;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * Cron helper. Uses Spring's 6-field format: second minute hour day-of-month month day-of-week,
 * e.g. "0 0 2 * * *" = every day at 02:00:00 in the job's time zone.
 */
public final class CronSchedule {

    private CronSchedule() {
    }

    /** Throws IllegalArgumentException with a readable message if either value is invalid. */
    public static void validate(String expression, String timeZone) {
        try {
            CronExpression.parse(expression);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid cron expression '" + expression + "': " + e.getMessage());
        }
        try {
            ZoneId.of(timeZone);
        } catch (DateTimeException e) {
            throw new IllegalArgumentException("Invalid time zone '" + timeZone + "'");
        }
    }

    /**
     * The first fire time strictly after {@code after}. The cron is evaluated in the job's zone
     * (so "02:00" means 02:00 local time, also across daylight-saving changes) and returned in UTC.
     */
    public static Instant nextAfter(String expression, String timeZone, Instant after) {
        ZonedDateTime localAfter = after.atZone(ZoneId.of(timeZone));
        ZonedDateTime next = CronExpression.parse(expression).next(localAfter);
        if (next == null) {
            throw new IllegalArgumentException("Cron expression '" + expression + "' never fires again");
        }
        return next.toInstant();
    }
}
