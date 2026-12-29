package com.taskrelay.worker;

import com.taskrelay.handler.HandlerRegistry;
import com.taskrelay.handler.JobContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/**
 * Executes ONE claimed run and saves the outcome. Runs on a pool thread, with NO database
 * transaction open while the handler works (rule 3): the claim transaction has already committed,
 * and each save below is its own tiny transaction.
 */
@Component
public class RunExecutor {

    private static final Logger log = LoggerFactory.getLogger(RunExecutor.class);
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() { };

    private final HandlerRegistry handlers;
    private final RunStore store;
    private final RetryPolicy retryPolicy;
    private final ObjectMapper objectMapper;
    private final WorkerMetrics metrics;
    private final Clock clock;

    public RunExecutor(HandlerRegistry handlers, RunStore store, RetryPolicy retryPolicy,
                       ObjectMapper objectMapper, WorkerMetrics metrics, Clock clock) {
        this.handlers = handlers;
        this.store = store;
        this.retryPolicy = retryPolicy;
        this.objectMapper = objectMapper;
        this.metrics = metrics;
        this.clock = clock;
    }

    public void execute(ClaimedRun run) {
        // A run whose previous holder crashed on its LAST attempt is reclaimed with attempt > maxAttempts.
        if (run.attempt() > run.maxAttempts()) {
            saveDead(run, "Worker lost the run (lease expired) on its final attempt");
            return;
        }

        Instant started = clock.instant();
        try {
            Map<String, Object> payload = objectMapper.readValue(run.payload(), MAP_TYPE);
            JobContext context = new JobContext(run.runId(), run.jobId(), run.attempt(), run.idempotencyKey(), payload);
            handlers.get(run.type()).execute(context);
            metrics.recordDuration(Duration.between(started, clock.instant()));

            if (store.markSuccess(run, clock.instant())) {
                metrics.succeeded();
            } else {
                stale(run);
            }
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt(); // keep the interrupt flag for the pool
            }
            metrics.recordDuration(Duration.between(started, clock.instant()));
            String error = e.getClass().getSimpleName() + ": " + e.getMessage();
            if (run.attempt() >= run.maxAttempts()) {
                saveDead(run, error);
            } else {
                Instant nextRunAt = clock.instant().plus(retryPolicy.delayAfter(run.attempt()));
                if (store.markRetry(run, error, clock.instant(), nextRunAt)) {
                    metrics.retried();
                    log.warn("Run {} attempt {}/{} failed, retry at {}: {}",
                            run.runId(), run.attempt(), run.maxAttempts(), nextRunAt, error);
                } else {
                    stale(run);
                }
            }
        }
    }

    private void saveDead(ClaimedRun run, String error) {
        if (store.markDead(run, error, clock.instant())) {
            metrics.dead();
            log.error("Run {} is DEAD after attempt {}: {}", run.runId(), run.attempt(), error);
        } else {
            stale(run);
        }
    }

    /** Rule 5 in action: our ticket no longer matches, so our result is thrown away. */
    private void stale(ClaimedRun run) {
        metrics.staleResult();
        log.warn("Run {} was reclaimed by another worker; discarding result of claim {} from {}",
                run.runId(), run.claimNumber(), run.workerId());
    }
}
