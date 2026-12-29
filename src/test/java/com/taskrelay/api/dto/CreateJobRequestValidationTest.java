package com.taskrelay.api.dto;

import com.taskrelay.job.JobType;
import com.taskrelay.job.ScheduleType;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** Tests for the cross-field rule CreateJobRequest.isScheduleValid(). */
class CreateJobRequestValidationTest {

    private static final Instant RUN_AT = Instant.parse("2026-12-30T08:00:00Z");

    static ValidatorFactory factory;
    static Validator validator;

    @BeforeAll
    static void setUp() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void tearDown() {
        factory.close();
    }

    private static CreateJobRequest request(ScheduleType type, Instant runAt, String cron, String zone) {
        return new CreateJobRequest("job", JobType.LOG_MESSAGE, null, type, runAt, cron, zone, null);
    }

    private boolean scheduleInvalid(CreateJobRequest request) {
        Set<ConstraintViolation<CreateJobRequest>> violations = validator.validate(request);
        return violations.stream().anyMatch(v -> v.getPropertyPath().toString().equals("scheduleValid"));
    }

    @Test
    void validOneTime() {
        assertThat(scheduleInvalid(request(ScheduleType.ONE_TIME, RUN_AT, null, null))).isFalse();
    }

    @Test
    void oneTimeWithoutRunAt() {
        assertThat(scheduleInvalid(request(ScheduleType.ONE_TIME, null, null, null))).isTrue();
    }

    @Test
    void oneTimeWithCron() {
        assertThat(scheduleInvalid(request(ScheduleType.ONE_TIME, RUN_AT, "0 0 * * * *", null))).isTrue();
    }

    @Test
    void validCron() {
        assertThat(scheduleInvalid(request(ScheduleType.CRON, null, "0 0 2 * * *", "Asia/Kolkata"))).isFalse();
    }

    @Test
    void cronWithoutTimeZone() {
        assertThat(scheduleInvalid(request(ScheduleType.CRON, null, "0 0 2 * * *", null))).isTrue();
    }

    @Test
    void cronWithBlankExpression() {
        assertThat(scheduleInvalid(request(ScheduleType.CRON, null, "  ", "UTC"))).isTrue();
    }
}
