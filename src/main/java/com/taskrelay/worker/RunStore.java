package com.taskrelay.worker;

import com.taskrelay.job.JobType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * All SQL that workers run against job_runs. Plain SQL (not JPA) because claiming needs
 * FOR UPDATE SKIP LOCKED and UPDATE ... RETURNING, and because every statement here must be
 * one short, self-contained transaction.
 *
 * Every method takes "now" as a parameter instead of reading a clock, so tests can move time forward.
 */
@Repository
public class RunStore {

    private static final int MAX_ERROR_LENGTH = 2000;

    /**
     * Rule 3 and 4. The inner SELECT picks due runs and locks them; SKIP LOCKED makes a second worker
     * skip rows the first one has locked instead of waiting, so two workers never get the same row.
     * The outer UPDATE stamps our ticket (worker id + new claim number) and a 30 s lease on them.
     * A run is "due" if it is SCHEDULED and run_at has passed, or RUNNING with an expired lease
     * (its worker probably crashed: this is crash recovery).
     */
    private static final String CLAIM_SQL = """
            UPDATE job_runs r
               SET status       = 'RUNNING',
                   worker_id    = :workerId,
                   claim_number = r.claim_number + 1,
                   attempt      = r.attempt + 1,
                   lease_until  = :leaseUntil,
                   updated_at   = :now
              FROM jobs j
             WHERE j.id = r.job_id
               AND r.id IN (
                     SELECT c.id
                       FROM job_runs c
                       JOIN jobs cj ON cj.id = c.job_id
                      WHERE cj.paused = FALSE
                        AND (   (c.status = 'SCHEDULED' AND c.run_at <= :now)
                             OR (c.status = 'RUNNING'   AND c.lease_until < :now))
                      ORDER BY c.run_at
                      LIMIT :limit
                      FOR UPDATE OF c SKIP LOCKED)
            RETURNING r.id, r.job_id, r.worker_id, r.claim_number, r.attempt, r.idempotency_key,
                      r.scheduled_time, j.type, j.payload::text AS payload, j.max_attempts
            """;

    /** The ticket check used by every write below (rule 5). */
    private static final String OWNED_BY_CALLER =
            " WHERE id = :id AND worker_id = :workerId AND claim_number = :claimNumber AND status = 'RUNNING'";

    private final JdbcClient jdbc;

    public RunStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Claims up to {@code limit} due runs in one short transaction. Nothing is executed inside it. */
    @Transactional
    public List<ClaimedRun> claim(String workerId, Instant now, Duration lease, int limit) {
        if (limit <= 0) {
            return List.of();
        }
        return jdbc.sql(CLAIM_SQL)
                .param("workerId", workerId)
                .param("leaseUntil", utc(now.plus(lease)))
                .param("now", utc(now))
                .param("limit", limit)
                .query(RunStore::mapClaim)
                .list();
    }

    /** Heartbeat: extend the lease. False means we no longer own the run (someone reclaimed it). */
    public boolean renewLease(ClaimedRun run, Instant now, Duration lease) {
        return owned(jdbc.sql("UPDATE job_runs SET lease_until = :leaseUntil, updated_at = :now" + OWNED_BY_CALLER)
                .param("leaseUntil", utc(now.plus(lease))), run, now);
    }

    public boolean markSuccess(ClaimedRun run, Instant now) {
        return owned(jdbc.sql("""
                        UPDATE job_runs
                           SET status = 'SUCCESS', lease_until = NULL, last_error = NULL, updated_at = :now
                        """ + OWNED_BY_CALLER), run, now);
    }

    /** Failed but has attempts left: back to SCHEDULED, picked up again at {@code nextRunAt} (rule 2). */
    public boolean markRetry(ClaimedRun run, String error, Instant now, Instant nextRunAt) {
        return owned(jdbc.sql("""
                        UPDATE job_runs
                           SET status = 'SCHEDULED', run_at = :nextRunAt, lease_until = NULL,
                               last_error = :error, updated_at = :now
                        """ + OWNED_BY_CALLER)
                .param("nextRunAt", utc(nextRunAt))
                .param("error", truncate(error)), run, now);
    }

    /** Out of attempts: DEAD. Only POST /api/runs/{id}/retry brings it back. */
    public boolean markDead(ClaimedRun run, String error, Instant now) {
        return owned(jdbc.sql("""
                        UPDATE job_runs
                           SET status = 'DEAD', lease_until = NULL, last_error = :error, updated_at = :now
                        """ + OWNED_BY_CALLER)
                .param("error", truncate(error)), run, now);
    }

    /** Adds the ticket parameters, runs the update, and reports whether our ticket still matched. */
    private boolean owned(JdbcClient.StatementSpec statement, ClaimedRun run, Instant now) {
        int rows = statement
                .param("now", utc(now))
                .param("id", run.runId())
                .param("workerId", run.workerId())
                .param("claimNumber", run.claimNumber())
                .update();
        return rows == 1;
    }

    private static ClaimedRun mapClaim(ResultSet rs, int rowNum) throws SQLException {
        return new ClaimedRun(
                rs.getLong("id"),
                rs.getLong("job_id"),
                rs.getString("worker_id"),
                rs.getLong("claim_number"),
                rs.getInt("attempt"),
                rs.getString("idempotency_key"),
                rs.getObject("scheduled_time", OffsetDateTime.class).toInstant(),
                JobType.valueOf(rs.getString("type")),
                rs.getString("payload"),
                rs.getInt("max_attempts"));
    }

    /** The PostgreSQL driver maps OffsetDateTime to TIMESTAMPTZ; always UTC (rule 9). */
    static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    private static String truncate(String error) {
        if (error == null) {
            return null;
        }
        return error.length() <= MAX_ERROR_LENGTH ? error : error.substring(0, MAX_ERROR_LENGTH);
    }
}
