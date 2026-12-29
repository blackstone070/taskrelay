package com.taskrelay.cron;

import com.taskrelay.job.CronSchedule;
import com.taskrelay.job.JobRun;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * Turns cron schedules into job_runs. Every worker runs this; they cooperate safely because:
 *  - FOR UPDATE SKIP LOCKED: two planners never work on the same job at the same moment;
 *  - ON CONFLICT (job_id, scheduled_time) DO NOTHING: even if they did, rule 8's unique
 *    constraint guarantees only one run per fire time.
 *
 * Runs are created up to {@code lookahead} ahead of time; workers only claim them once run_at has passed.
 * Fire times missed by more than {@code misfireGrace} (e.g. all workers were down) are skipped,
 * so a long outage doesn't cause a burst of old runs.
 */
@Component
@ConditionalOnProperty(name = "taskrelay.cron.enabled", havingValue = "true", matchIfMissing = true)
public class CronPlanner {

    private static final Logger log = LoggerFactory.getLogger(CronPlanner.class);
    private static final int JOBS_PER_PASS = 100;
    private static final int MAX_RUNS_PER_JOB_PER_PASS = 100;

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final Duration lookahead;
    private final Duration misfireGrace;

    public CronPlanner(JdbcClient jdbc, TransactionTemplate transactions, Clock clock,
                       @Value("${taskrelay.cron.lookahead:PT1M}") Duration lookahead,
                       @Value("${taskrelay.cron.misfire-grace:PT1M}") Duration misfireGrace) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.clock = clock;
        this.lookahead = lookahead;
        this.misfireGrace = misfireGrace;
    }

    @Scheduled(fixedDelayString = "${taskrelay.cron.plan-interval:PT5S}")
    public void scheduledPass() {
        try {
            planDueJobs(clock.instant());
        } catch (Exception e) {
            log.error("Cron planning pass failed; will try again", e);
        }
    }

    private record CronJob(long id, String expression, String timeZone, Instant nextFireAt) {
    }

    /**
     * One short transaction. Returns how many new runs were inserted (useful in tests).
     * TransactionTemplate instead of @Transactional: scheduledPass() calls this method on "this",
     * which would bypass Spring's @Transactional proxy, and FOR UPDATE only locks inside a transaction.
     */
    public int planDueJobs(Instant now) {
        Integer inserted = transactions.execute(status -> planInTransaction(now));
        return inserted == null ? 0 : inserted;
    }

    private int planInTransaction(Instant now) {
        Instant horizon = now.plus(lookahead);
        List<CronJob> jobs = jdbc.sql("""
                        SELECT id, cron_expression, time_zone, next_fire_at
                          FROM jobs
                         WHERE schedule_type = 'CRON' AND paused = FALSE AND next_fire_at <= :horizon
                         ORDER BY next_fire_at
                         LIMIT :limit
                         FOR UPDATE SKIP LOCKED
                        """)
                .param("horizon", utc(horizon))
                .param("limit", JOBS_PER_PASS)
                .query((rs, i) -> new CronJob(
                        rs.getLong("id"),
                        rs.getString("cron_expression"),
                        rs.getString("time_zone"),
                        rs.getObject("next_fire_at", OffsetDateTime.class).toInstant()))
                .list();

        int inserted = 0;
        for (CronJob job : jobs) {
            Instant fire = job.nextFireAt();
            if (fire.isBefore(now.minus(misfireGrace))) {
                log.warn("Cron job {} missed fire time {}; skipping to the next one", job.id(), fire);
                fire = CronSchedule.nextAfter(job.expression(), job.timeZone(), now);
            }
            int created = 0;
            while (!fire.isAfter(horizon) && created < MAX_RUNS_PER_JOB_PER_PASS) {
                inserted += insertRun(job.id(), fire, now);
                created++;
                fire = CronSchedule.nextAfter(job.expression(), job.timeZone(), fire);
            }
            jdbc.sql("UPDATE jobs SET next_fire_at = :next WHERE id = :id")
                    .param("next", utc(fire))
                    .param("id", job.id())
                    .update();
        }
        return inserted;
    }

    private int insertRun(long jobId, Instant fireTime, Instant now) {
        return jdbc.sql("""
                        INSERT INTO job_runs (job_id, scheduled_time, run_at, status, attempt, idempotency_key,
                                              claim_number, created_at, updated_at)
                        VALUES (:jobId, :fire, :fire, 'SCHEDULED', 0, :key, 0, :now, :now)
                        ON CONFLICT (job_id, scheduled_time) DO NOTHING
                        """)
                .param("jobId", jobId)
                .param("fire", utc(fireTime))
                .param("key", JobRun.idempotencyKeyFor(jobId, fireTime))
                .param("now", utc(now))
                .update();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
