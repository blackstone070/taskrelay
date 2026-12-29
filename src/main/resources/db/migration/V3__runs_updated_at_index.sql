-- GET /api/runs lists runs of all jobs, most recently changed first (dashboard live feed).
-- Without this index, every refresh would sort the whole job_runs table.
CREATE INDEX job_runs_updated_at_idx ON job_runs (updated_at DESC, id DESC);
