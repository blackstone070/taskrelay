package com.taskrelay.service;

import com.taskrelay.api.dto.StatsResponse;
import com.taskrelay.api.dto.StatsResponse.JobCounts;
import com.taskrelay.api.dto.StatsResponse.WorkerActivity;
import com.taskrelay.job.RunStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only aggregate numbers for the dashboard. Plain SQL with COUNT ... FILTER keeps each
 * number to one pass over the table, instead of loading rows into Java and counting there.
 */
@Service
public class StatsService {

    private final JdbcClient jdbc;
    private final Clock clock;

    public StatsService(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    // One read-only transaction so all three queries see the same snapshot (REPEATABLE READ).
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public StatsResponse stats() {
        JobCounts jobs = jdbc.sql("""
                        SELECT COUNT(*)                                        AS total,
                               COUNT(*) FILTER (WHERE NOT paused)              AS active,
                               COUNT(*) FILTER (WHERE paused)                  AS paused,
                               COUNT(*) FILTER (WHERE schedule_type = 'CRON')  AS cron,
                               COUNT(*) FILTER (WHERE schedule_type = 'ONE_TIME') AS one_time
                          FROM jobs
                        """)
                .query((rs, n) -> new JobCounts(rs.getLong("total"), rs.getLong("active"),
                        rs.getLong("paused"), rs.getLong("cron"), rs.getLong("one_time")))
                .single();

        // Start every status at 0 so the dashboard always gets all four keys, in life-cycle order.
        Map<String, Long> runsByStatus = new LinkedHashMap<>();
        for (RunStatus s : RunStatus.values()) {
            runsByStatus.put(s.name(), 0L);
        }
        jdbc.sql("SELECT status, COUNT(*) AS n FROM job_runs GROUP BY status")
                .query((rs, n) -> Map.entry(rs.getString("status"), rs.getLong("n")))
                .list()
                .forEach(e -> runsByStatus.put(e.getKey(), e.getValue()));

        List<WorkerActivity> workers = jdbc.sql("""
                        SELECT worker_id,
                               COUNT(*) FILTER (WHERE status = 'SUCCESS') AS succeeded,
                               COUNT(*) FILTER (WHERE status = 'RUNNING') AS running,
                               COUNT(*) FILTER (WHERE status = 'DEAD')    AS dead,
                               MAX(updated_at)                            AS last_activity
                          FROM job_runs
                         WHERE worker_id IS NOT NULL
                         GROUP BY worker_id
                         ORDER BY worker_id
                        """)
                .query((rs, n) -> new WorkerActivity(rs.getString("worker_id"), rs.getLong("succeeded"),
                        rs.getLong("running"), rs.getLong("dead"), toInstant(rs.getTimestamp("last_activity"))))
                .list();

        return new StatsResponse(clock.instant(), jobs, runsByStatus, workers);
    }

    private static Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
