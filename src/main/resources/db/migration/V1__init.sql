-- TaskRelay schema, version 1.
-- Rule 1: job definitions (jobs) are kept separate from executions (job_runs).
-- All timestamps are TIMESTAMPTZ and the app always writes UTC (rule 9).

CREATE TABLE jobs (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name            VARCHAR(200)  NOT NULL,
    type            VARCHAR(32)   NOT NULL CHECK (type IN ('LOG_MESSAGE', 'HTTP_CALL')),
    payload         JSONB         NOT NULL DEFAULT '{}'::jsonb,
    schedule_type   VARCHAR(16)   NOT NULL CHECK (schedule_type IN ('ONE_TIME', 'CRON')),
    run_at          TIMESTAMPTZ,              -- ONE_TIME jobs only
    cron_expression VARCHAR(120),             -- CRON jobs only
    time_zone       VARCHAR(64),              -- CRON jobs only, e.g. 'Asia/Kolkata'
    max_attempts    INT           NOT NULL CHECK (max_attempts BETWEEN 1 AND 20),
    paused          BOOLEAN       NOT NULL DEFAULT FALSE,
    created_at      TIMESTAMPTZ   NOT NULL,
    updated_at      TIMESTAMPTZ   NOT NULL,
    -- The database also enforces the "one-time vs cron" shape, as a safety net behind API validation.
    CONSTRAINT jobs_schedule_shape CHECK (
        (schedule_type = 'ONE_TIME' AND run_at IS NOT NULL AND cron_expression IS NULL)
     OR (schedule_type = 'CRON' AND cron_expression IS NOT NULL AND time_zone IS NOT NULL)
    )
);

CREATE TABLE job_runs (
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    job_id           BIGINT        NOT NULL REFERENCES jobs (id),
    scheduled_time   TIMESTAMPTZ   NOT NULL,  -- the slot this run belongs to; never changes
    run_at           TIMESTAMPTZ   NOT NULL,  -- when it may next be picked up; moves later on retry
    status           VARCHAR(16)   NOT NULL CHECK (status IN ('SCHEDULED', 'RUNNING', 'SUCCESS', 'DEAD')),
    attempt          INT           NOT NULL DEFAULT 0,
    idempotency_key  VARCHAR(100)  NOT NULL,
    -- Claim columns, used from Stage 2/3 onwards (rules 4 and 5).
    worker_id        VARCHAR(100),
    claim_number     BIGINT        NOT NULL DEFAULT 0,
    lease_until      TIMESTAMPTZ,
    last_error       TEXT,
    created_at       TIMESTAMPTZ   NOT NULL,
    updated_at       TIMESTAMPTZ   NOT NULL,
    -- Rule 8: a job can have only one run per scheduled time.
    CONSTRAINT job_runs_job_slot_uk UNIQUE (job_id, scheduled_time),
    -- Rule 7: stable key handed to handlers so repeated deliveries can be detected.
    CONSTRAINT job_runs_idempotency_key_uk UNIQUE (idempotency_key)
);

-- Workers will look for "SCHEDULED runs whose run_at has passed"; this index makes that fast.
CREATE INDEX job_runs_due_idx ON job_runs (run_at) WHERE status = 'SCHEDULED';
-- GET /api/jobs/{id}/runs
CREATE INDEX job_runs_job_id_idx ON job_runs (job_id);
