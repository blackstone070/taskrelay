-- Stage 2-4 additions.

-- Finding RUNNING runs whose lease has expired (crash recovery) must also be fast.
CREATE INDEX job_runs_expired_lease_idx ON job_runs (lease_until) WHERE status = 'RUNNING';

-- Stage 4: the next cron fire time (UTC) that has not been turned into a job_run yet.
ALTER TABLE jobs ADD COLUMN next_fire_at TIMESTAMPTZ;
CREATE INDEX jobs_cron_due_idx ON jobs (next_fire_at) WHERE schedule_type = 'CRON' AND paused = FALSE;
