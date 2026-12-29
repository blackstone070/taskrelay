package com.taskrelay.service;

import com.taskrelay.api.dto.CreateJobRequest;
import com.taskrelay.api.dto.JobResponse;
import com.taskrelay.error.JobNotFoundException;
import com.taskrelay.job.Job;
import com.taskrelay.job.JobRepository;
import com.taskrelay.job.JobRun;
import com.taskrelay.job.JobRunRepository;
import com.taskrelay.job.JobType;
import com.taskrelay.job.RunStatus;
import com.taskrelay.job.ScheduleType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

import com.taskrelay.handler.HttpCallHandler;
import com.taskrelay.handler.HttpCallProperties;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Fast unit tests: no Spring, no database. Repositories are Mockito mocks. */
@ExtendWith(MockitoExtension.class)
class JobServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-29T10:00:00Z");

    @Mock
    JobRepository jobRepository;
    @Mock
    JobRunRepository jobRunRepository;

    JobService service;

    @BeforeEach
    void setUp() {
        Clock fixedClock = Clock.fixed(NOW, ZoneOffset.UTC);
        HttpCallHandler http = new HttpCallHandler(new HttpCallProperties(List.of("api.example.com"), Duration.ofSeconds(1), Duration.ofSeconds(1)));
        service = new JobService(jobRepository, jobRunRepository, http, JsonMapper.builder().build(), fixedClock);
    }

    /** Pretend to be the database: give the saved job an id, like the IDENTITY column would. */
    private void databaseAssignsId(long id) {
        when(jobRepository.save(any(Job.class))).thenAnswer(invocation -> {
            Job job = invocation.getArgument(0);
            ReflectionTestUtils.setField(job, "id", id);
            return job;
        });
    }

    @Test
    void oneTimeJobCreatesJobAndOneScheduledRun() {
        databaseAssignsId(42L);
        Instant runAt = Instant.parse("2026-12-30T08:00:00Z");
        var request = new CreateJobRequest("say hi", JobType.LOG_MESSAGE, Map.of("message", "hi"),
                ScheduleType.ONE_TIME, runAt, null, null, null);

        JobResponse response = service.createJob(request);

        assertThat(response.id()).isEqualTo(42L);
        assertThat(response.maxAttempts()).isEqualTo(CreateJobRequest.DEFAULT_MAX_ATTEMPTS);
        assertThat(response.payload()).containsEntry("message", "hi");
        assertThat(response.createdAt()).isEqualTo(NOW);

        ArgumentCaptor<JobRun> runCaptor = ArgumentCaptor.forClass(JobRun.class);
        verify(jobRunRepository).save(runCaptor.capture());
        JobRun run = runCaptor.getValue();
        assertThat(run.getJobId()).isEqualTo(42L);
        assertThat(run.getStatus()).isEqualTo(RunStatus.SCHEDULED);
        assertThat(run.getScheduledTime()).isEqualTo(runAt);
        assertThat(run.getRunAt()).isEqualTo(runAt);
        assertThat(run.getAttempt()).isZero();
        assertThat(run.getIdempotencyKey()).isEqualTo("job-42-" + runAt.toEpochMilli());
    }

    @Test
    void cronJobDoesNotCreateARunYet() {
        databaseAssignsId(7L);
        var request = new CreateJobRequest("nightly", JobType.LOG_MESSAGE, null,
                ScheduleType.CRON, null, "0 0 2 * * *", "Asia/Kolkata", 5);

        JobResponse response = service.createJob(request);

        assertThat(response.payload()).isEmpty();
        assertThat(response.maxAttempts()).isEqualTo(5);
        verify(jobRunRepository, never()).save(any());
    }

    @Test
    void getJobThrowsWhenMissing() {
        when(jobRepository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getJob(99L))
                .isInstanceOf(JobNotFoundException.class)
                .hasMessage("Job 99 not found");
    }

    @Test
    void idempotencyKeyIsStableForSameSlot() {
        Instant slot = Instant.parse("2026-12-30T08:00:00Z");
        assertThat(JobRun.idempotencyKeyFor(1L, slot)).isEqualTo(JobRun.idempotencyKeyFor(1L, slot));
        assertThat(JobRun.idempotencyKeyFor(1L, slot)).isNotEqualTo(JobRun.idempotencyKeyFor(2L, slot));
    }
}
