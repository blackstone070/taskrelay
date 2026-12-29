package com.taskrelay.job;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CronScheduleTest {

    @Test
    void cronIsEvaluatedInTheJobsTimeZone() {
        // 02:00 in Kolkata (UTC+5:30) is 20:30 UTC the previous day.
        Instant next = CronSchedule.nextAfter("0 0 2 * * *", "Asia/Kolkata", Instant.parse("2026-12-29T12:00:00Z"));
        assertThat(next).isEqualTo(Instant.parse("2026-12-29T20:30:00Z"));
    }

    @Test
    void sameCronDifferentZoneGivesDifferentInstant() {
        Instant after = Instant.parse("2026-12-29T00:00:00Z");
        assertThat(CronSchedule.nextAfter("0 0 9 * * *", "UTC", after))
                .isNotEqualTo(CronSchedule.nextAfter("0 0 9 * * *", "America/New_York", after));
    }

    @Test
    void invalidValuesAreRejected() {
        assertThatThrownBy(() -> CronSchedule.validate("bad", "UTC")).hasMessageContaining("Invalid cron expression");
        assertThatThrownBy(() -> CronSchedule.validate("0 0 2 * * *", "Nowhere/City")).hasMessageContaining("Invalid time zone");
    }
}
