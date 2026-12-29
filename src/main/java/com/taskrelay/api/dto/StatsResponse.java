package com.taskrelay.api.dto;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Body of GET /api/stats: the numbers behind the dashboard's overview cards. */
public record StatsResponse(
        Instant generatedAt,
        JobCounts jobs,
        Map<String, Long> runsByStatus,
        List<WorkerActivity> workers
) {

    public record JobCounts(long total, long active, long paused, long cron, long oneTime) {
    }

    /** One row per worker ID that has ever claimed a run. lastActivity = newest updated_at among its runs. */
    public record WorkerActivity(String workerId, long succeeded, long running, long dead, Instant lastActivity) {
    }
}
