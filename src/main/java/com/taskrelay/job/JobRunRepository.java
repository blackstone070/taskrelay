package com.taskrelay.job;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;

public interface JobRunRepository extends JpaRepository<JobRun, Long> {

    /** Spring Data builds the SQL from the method name: WHERE job_id = ? */
    Page<JobRun> findByJobId(Long jobId, Pageable pageable);

    /** GET /api/runs?status=DEAD: WHERE status = ? */
    Page<JobRun> findByStatus(RunStatus status, Pageable pageable);

    /**
     * POST /api/runs/{id}/retry. The "AND status = 'DEAD'" makes it safe: it can never touch a run
     * that a worker owns. Returns the number of rows changed (0 or 1).
     */
    @Modifying(clearAutomatically = true) // forget cached entities so the next findById reads the new row
    @Query(value = """
            UPDATE job_runs
               SET status = 'SCHEDULED', attempt = 0, run_at = :now,
                   worker_id = NULL, lease_until = NULL, updated_at = :now
             WHERE id = :id AND status = 'DEAD'
            """, nativeQuery = true)
    int retryDeadRun(@Param("id") Long id, @Param("now") Instant now);
}
