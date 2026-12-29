package com.taskrelay.worker;

import com.taskrelay.IntegrationTestBase;
import com.taskrelay.cron.CronPlanner;
import com.taskrelay.handler.HandlerRegistry;
import com.taskrelay.handler.JobContext;
import com.taskrelay.handler.JobHandler;
import com.taskrelay.job.JobType;
import com.taskrelay.job.RunStatus;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.random.RandomGenerator;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The four required correctness tests, against real PostgreSQL row locks.
 * Time is passed in explicitly ("T", "T + 31 s"), so lease expiry is tested without sleeping.
 */
class WorkerIT extends IntegrationTestBase {

    private static final Duration LEASE = Duration.ofSeconds(30);
    private static final Instant T = Instant.parse("2031-06-01T12:00:00Z");

    @Autowired
    RunStore store;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    CronPlanner cronPlanner;

    @BeforeEach
    void cleanDatabase() {
        jdbc.sql("TRUNCATE job_runs, jobs RESTART IDENTITY CASCADE").update();
    }

    // ---------- test data helpers ----------

    private long insertJob(int maxAttempts) {
        return jdbc.sql("""
                        INSERT INTO jobs (name, type, payload, schedule_type, run_at, max_attempts, created_at, updated_at)
                        VALUES ('test', 'LOG_MESSAGE', '{"message":"hi"}', 'ONE_TIME', :runAt, :max, :now, :now)
                        RETURNING id
                        """)
                .param("runAt", utc(T.minusSeconds(60)))
                .param("max", maxAttempts)
                .param("now", utc(T.minusSeconds(60)))
                .query(Long.class).single();
    }

    /** One due run (run_at one minute before T). */
    private long insertDueRun(long jobId, int slot) {
        Instant scheduled = T.minusSeconds(60).plusMillis(slot);
        return jdbc.sql("""
                        INSERT INTO job_runs (job_id, scheduled_time, run_at, status, attempt, idempotency_key,
                                              claim_number, created_at, updated_at)
                        VALUES (:jobId, :t, :t, 'SCHEDULED', 0, :key, 0, :t, :t)
                        RETURNING id
                        """)
                .param("jobId", jobId)
                .param("t", utc(scheduled))
                .param("key", "test-" + jobId + "-" + slot)
                .query(Long.class).single();
    }

    private String statusOf(long runId) {
        return jdbc.sql("SELECT status FROM job_runs WHERE id = :id").param("id", runId).query(String.class).single();
    }

    private static OffsetDateTime utc(Instant i) {
        return i.atOffset(ZoneOffset.UTC);
    }

    // ---------- Required test 1 ----------

    @Test
    void twoWorkersNeverClaimTheSameRunWhileLeaseIsValid() throws Exception {
        long jobId = insertJob(3);
        for (int i = 0; i < 200; i++) {
            insertDueRun(jobId, i);
        }

        // Both workers claim at the same moment, many times, each taking small batches.
        CountDownLatch startTogether = new CountDownLatch(1);
        Callable<List<Long>> worker = () -> {
            String id = Thread.currentThread().getName();
            startTogether.await();
            List<Long> mine = new ArrayList<>();
            List<ClaimedRun> batch;
            do {
                batch = store.claim(id, T, LEASE, 7);
                batch.forEach(r -> mine.add(r.runId()));
            } while (!batch.isEmpty());
            return mine;
        };
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<List<Long>> a = pool.submit(worker);
            Future<List<Long>> b = pool.submit(worker);
            startTogether.countDown();

            List<Long> claimedByA = a.get();
            List<Long> claimedByB = b.get();

            Set<Long> overlap = new HashSet<>(claimedByA);
            overlap.retainAll(claimedByB);
            assertThat(overlap).as("runs claimed by both workers").isEmpty();
            assertThat(claimedByA.size() + claimedByB.size()).isEqualTo(200);
        } finally {
            pool.shutdownNow();
        }

        // While leases are valid (T + 29 s), nobody can claim them again.
        assertThat(store.claim("worker-C", T.plusSeconds(29), LEASE, 500)).isEmpty();
    }

    // ---------- Required test 2 ----------

    @Test
    void expiredLeaseIsRecoveredByAnotherWorker() {
        long runId = insertDueRun(insertJob(3), 0);

        List<ClaimedRun> first = store.claim("worker-A", T, LEASE, 10);
        assertThat(first).singleElement().satisfies(r -> {
            assertThat(r.claimNumber()).isEqualTo(1);
            assertThat(r.attempt()).isEqualTo(1);
        });

        // worker-A "crashes": no heartbeat. Lease still valid at T + 29 s.
        assertThat(store.claim("worker-B", T.plusSeconds(29), LEASE, 10)).isEmpty();

        // At T + 31 s the lease has expired and worker-B recovers the run.
        List<ClaimedRun> recovered = store.claim("worker-B", T.plusSeconds(31), LEASE, 10);
        assertThat(recovered).singleElement().satisfies(r -> {
            assertThat(r.runId()).isEqualTo(runId);
            assertThat(r.workerId()).isEqualTo("worker-B");
            assertThat(r.claimNumber()).isEqualTo(2);
            assertThat(r.attempt()).isEqualTo(2);
        });
    }

    @Test
    void heartbeatKeepsTheLeaseAlive() {
        insertDueRun(insertJob(3), 0);
        ClaimedRun run = store.claim("worker-A", T, LEASE, 10).getFirst();

        assertThat(store.renewLease(run, T.plusSeconds(20), LEASE)).isTrue(); // lease now ends at T + 50 s

        assertThat(store.claim("worker-B", T.plusSeconds(40), LEASE, 10)).isEmpty();
    }

    // ---------- Required test 3 ----------

    @Test
    void workerWithOldClaimCannotSaveItsResult() {
        long runId = insertDueRun(insertJob(3), 0);
        ClaimedRun oldClaim = store.claim("worker-A", T, LEASE, 10).getFirst();
        ClaimedRun newClaim = store.claim("worker-B", T.plusSeconds(31), LEASE, 10).getFirst();

        // The slow old worker finally finishes: every write is rejected.
        assertThat(store.renewLease(oldClaim, T.plusSeconds(32), LEASE)).isFalse();
        assertThat(store.markSuccess(oldClaim, T.plusSeconds(32))).isFalse();
        assertThat(store.markRetry(oldClaim, "boom", T.plusSeconds(32), T.plusSeconds(40))).isFalse();
        assertThat(store.markDead(oldClaim, "boom", T.plusSeconds(32))).isFalse();
        assertThat(statusOf(runId)).isEqualTo("RUNNING");

        // The current owner can.
        assertThat(store.markSuccess(newClaim, T.plusSeconds(33))).isTrue();
        assertThat(statusOf(runId)).isEqualTo("SUCCESS");
        String owner = jdbc.sql("SELECT worker_id FROM job_runs WHERE id = :id").param("id", runId).query(String.class).single();
        assertThat(owner).isEqualTo("worker-B");
    }

    // ---------- Required test 4 ----------

    @Test
    void retriesStopAtMaxAttemptsAndRunBecomesDead() {
        long runId = insertDueRun(insertJob(3), 0);
        AtomicInteger executions = new AtomicInteger();
        RunExecutor executor = executorWithFailingHandler(executions);

        // Keep claiming and executing until nothing is due. Each pass is "later" than any backoff.
        for (int pass = 1; pass <= 10; pass++) {
            Instant now = T.plus(Duration.ofHours(pass)); // always after the (real-clock) retry time
            List<ClaimedRun> claimed = store.claim("worker-A", now, LEASE, 10);
            if (claimed.isEmpty()) {
                break;
            }
            claimed.forEach(executor::execute);
        }

        assertThat(executions.get()).isEqualTo(3);
        assertThat(statusOf(runId)).isEqualTo(RunStatus.DEAD.name());
        String error = jdbc.sql("SELECT last_error FROM job_runs WHERE id = :id").param("id", runId).query(String.class).single();
        assertThat(error).contains("simulated failure");
    }

    @Test
    void failedRunIsRescheduledWithBackoff() {
        long runId = insertDueRun(insertJob(3), 0);
        RunExecutor executor = executorWithFailingHandler(new AtomicInteger());

        Instant before = Instant.now();
        executor.execute(store.claim("worker-A", T, LEASE, 10).getFirst());

        assertThat(statusOf(runId)).isEqualTo("SCHEDULED");
        Instant runAt = jdbc.sql("SELECT run_at FROM job_runs WHERE id = :id").param("id", runId)
                .query(OffsetDateTime.class).single().toInstant();
        // RetryPolicy below: base 10 s, so after attempt 1 the delay is between 5 s and 10 s.
        assertThat(runAt).isBetween(before.plusSeconds(5), Instant.now().plusSeconds(10));
    }

    /** A RunExecutor whose LOG_MESSAGE handler always throws. */
    private RunExecutor executorWithFailingHandler(AtomicInteger executions) {
        JobHandler failingLog = new JobHandler() {
            public JobType type() { return JobType.LOG_MESSAGE; }
            public void execute(JobContext context) {
                executions.incrementAndGet();
                throw new IllegalStateException("simulated failure");
            }
        };
        JobHandler unusedHttp = new JobHandler() {
            public JobType type() { return JobType.HTTP_CALL; }
            public void execute(JobContext context) { }
        };
        return new RunExecutor(
                new HandlerRegistry(List.of(failingLog, unusedHttp)),
                store,
                new RetryPolicy(Duration.ofSeconds(10), Duration.ofMinutes(5), RandomGenerator.getDefault()),
                JsonMapper.builder().build(),
                new WorkerMetrics(new SimpleMeterRegistry()),
                Clock.systemUTC());
    }

    // ---------- Pause + cron ----------

    @Test
    void runsOfPausedJobsAreNotClaimed() {
        long jobId = insertJob(3);
        insertDueRun(jobId, 0);
        jdbc.sql("UPDATE jobs SET paused = TRUE WHERE id = :id").param("id", jobId).update();

        assertThat(store.claim("worker-A", T, LEASE, 10)).isEmpty();

        jdbc.sql("UPDATE jobs SET paused = FALSE WHERE id = :id").param("id", jobId).update();
        assertThat(store.claim("worker-A", T, LEASE, 10)).hasSize(1);
    }

    @Test
    void cronPlannerCreatesEachFireTimeOnce() {
        Instant now = Instant.parse("2031-06-01T12:00:00Z");
        jdbc.sql("""
                        INSERT INTO jobs (name, type, payload, schedule_type, cron_expression, time_zone, max_attempts,
                                          next_fire_at, created_at, updated_at)
                        VALUES ('every 10 s', 'LOG_MESSAGE', '{}', 'CRON', '*/10 * * * * *', 'UTC', 3, :next, :now, :now)
                        """)
                .param("next", utc(now.plusSeconds(10)))
                .param("now", utc(now))
                .update();

        int first = cronPlanner.planDueJobs(now);   // fire times in (now, now + 1 min]: 6 of them
        int second = cronPlanner.planDueJobs(now);  // nothing new: next_fire_at moved past the horizon

        assertThat(first).isEqualTo(6);
        assertThat(second).isZero();
        long runs = jdbc.sql("SELECT count(*) FROM job_runs").query(Long.class).single();
        assertThat(runs).isEqualTo(6);
    }
}
