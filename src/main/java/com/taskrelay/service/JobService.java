package com.taskrelay.service;

import com.taskrelay.api.dto.CreateJobRequest;
import com.taskrelay.api.dto.JobResponse;
import com.taskrelay.api.dto.PageResponse;
import com.taskrelay.api.dto.RunResponse;
import com.taskrelay.error.InvalidJobException;
import com.taskrelay.error.InvalidStateException;
import com.taskrelay.error.JobNotFoundException;
import com.taskrelay.error.NotFoundException;
import com.taskrelay.handler.HttpCallHandler;
import com.taskrelay.job.CronSchedule;
import com.taskrelay.job.Job;
import com.taskrelay.job.JobRepository;
import com.taskrelay.job.JobRun;
import com.taskrelay.job.JobRunRepository;
import com.taskrelay.job.JobType;
import com.taskrelay.job.RunStatus;
import com.taskrelay.job.ScheduleType;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;

/** Business logic for jobs and runs. Controllers stay thin and call this class. */
@Service
public class JobService {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() { };

    private final JobRepository jobRepository;
    private final JobRunRepository jobRunRepository;
    private final HttpCallHandler httpCallHandler;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    // Constructor injection: Spring passes the beans in; easy to replace with mocks in unit tests.
    public JobService(JobRepository jobRepository, JobRunRepository jobRunRepository,
                      HttpCallHandler httpCallHandler, ObjectMapper objectMapper, Clock clock) {
        this.jobRepository = jobRepository;
        this.jobRunRepository = jobRunRepository;
        this.httpCallHandler = httpCallHandler;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    /**
     * Saves the job and, for a ONE_TIME job, its single run, in ONE transaction:
     * either both rows exist or neither does. CRON runs are created by CronPlanner.
     */
    @Transactional
    public JobResponse createJob(CreateJobRequest request) {
        Instant now = clock.instant();
        validateContent(request);
        String payloadJson = objectMapper.writeValueAsString(request.payloadOrEmpty());

        Job job = new Job(
                request.name(),
                request.type(),
                payloadJson,
                request.scheduleType(),
                request.runAt(),
                request.cronExpression(),
                request.timeZone(),
                request.maxAttemptsOrDefault(),
                now);
        if (job.getScheduleType() == ScheduleType.CRON) {
            job.setNextFireAt(CronSchedule.nextAfter(job.getCronExpression(), job.getTimeZone(), now));
        }
        job = jobRepository.save(job); // the database assigns the id here

        if (job.getScheduleType() == ScheduleType.ONE_TIME) {
            jobRunRepository.save(JobRun.scheduled(job.getId(), job.getRunAt(), now));
        }
        return toResponse(job);
    }

    /** Checks that go beyond simple field annotations. */
    private void validateContent(CreateJobRequest request) {
        try {
            if (request.scheduleType() == ScheduleType.CRON) {
                CronSchedule.validate(request.cronExpression(), request.timeZone());
            }
            if (request.type() == JobType.HTTP_CALL) {
                httpCallHandler.validateTarget(request.payloadOrEmpty());
            }
        } catch (IllegalArgumentException e) {
            throw new InvalidJobException(e.getMessage());
        }
    }

    @Transactional(readOnly = true)
    public JobResponse getJob(Long id) {
        return toResponse(findJob(id));
    }

    @Transactional(readOnly = true)
    public PageResponse<JobResponse> listJobs(Pageable pageable) {
        return PageResponse.of(jobRepository.findAll(pageable), this::toResponse);
    }

    /** JPA "dirty checking": changing the loaded entity inside @Transactional is enough; no save() call needed. */
    @Transactional
    public JobResponse pause(Long id) {
        Job job = findJob(id);
        job.pause(clock.instant());
        return toResponse(job);
    }

    @Transactional
    public JobResponse resume(Long id) {
        Job job = findJob(id);
        Instant now = clock.instant();
        Instant nextFire = job.getScheduleType() == ScheduleType.CRON
                ? CronSchedule.nextAfter(job.getCronExpression(), job.getTimeZone(), now)
                : null;
        job.resume(now, nextFire);
        return toResponse(job);
    }

    @Transactional(readOnly = true)
    public PageResponse<RunResponse> listRuns(Long jobId, Pageable pageable) {
        findJob(jobId); // 404 for an unknown job instead of an empty page
        return PageResponse.of(jobRunRepository.findByJobId(jobId, pageable), RunResponse::from);
    }

    /** Runs of all jobs, optionally only one status; used by the dashboard's live run feed. */
    @Transactional(readOnly = true)
    public PageResponse<RunResponse> listAllRuns(RunStatus status, Pageable pageable) {
        var page = status == null
                ? jobRunRepository.findAll(pageable)
                : jobRunRepository.findByStatus(status, pageable);
        return PageResponse.of(page, RunResponse::from);
    }

    /** Only DEAD runs can be retried; the attempt counter starts again from zero. */
    @Transactional
    public RunResponse retryRun(Long runId) {
        int changed = jobRunRepository.retryDeadRun(runId, clock.instant());
        if (changed == 0) {
            JobRun run = jobRunRepository.findById(runId)
                    .orElseThrow(() -> new NotFoundException("Run " + runId + " not found"));
            throw new InvalidStateException("Run " + runId + " is " + run.getStatus() + "; only DEAD runs can be retried");
        }
        return jobRunRepository.findById(runId).map(RunResponse::from)
                .orElseThrow(() -> new NotFoundException("Run " + runId + " not found"));
    }

    private Job findJob(Long id) {
        return jobRepository.findById(id).orElseThrow(() -> new JobNotFoundException(id));
    }

    private JobResponse toResponse(Job job) {
        return new JobResponse(
                job.getId(),
                job.getName(),
                job.getType(),
                objectMapper.readValue(job.getPayload(), MAP_TYPE),
                job.getScheduleType(),
                job.getRunAt(),
                job.getCronExpression(),
                job.getTimeZone(),
                job.getNextFireAt(),
                job.getMaxAttempts(),
                job.isPaused(),
                job.getCreatedAt(),
                job.getUpdatedAt());
    }
}
