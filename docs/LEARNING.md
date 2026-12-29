# TaskRelay learning guide

How every part works, in plain words, plus the interview questions each stage tends to attract.
Read it with the code open: every class named here is in `src/main/java/com/taskrelay/`.

---

## Stage 1: API, schema, validation

### Key classes

| Class | What it does, simply |
|---|---|
| `V1__init.sql` | Creates `jobs` (what to do) and `job_runs` (each execution). Flyway runs it once at startup and records that in `flyway_schema_history`. |
| `Job`, `JobRun` | JPA entities: Java objects mapped to those tables. `protected` no-arg constructors exist only because JPA needs them. |
| `JobRepository`, `JobRunRepository` | Interfaces. Spring Data writes the implementation (`save`, `findById`, `findAll(Pageable)`) at runtime. |
| `CreateJobRequest` | The JSON body of `POST /api/jobs` as a record. Annotations (`@NotBlank`, `@Min`) are checked because the controller writes `@Valid`. `isScheduleValid()` checks rules that involve two fields. |
| `JobService` | Business logic. `createJob` is `@Transactional`: the job row and its first run row are saved together or not at all. |
| `JobController` | HTTP only: read the request, call the service, return 201 + `Location`. |
| `GlobalExceptionHandler` | Turns exceptions into one JSON error shape (`ApiError`) everywhere. |
| `TimeConfig` | One `Clock` bean in UTC. Tests replace it with a fixed clock. |

### Why jobs and runs are separate tables
A cron job runs many times. If results lived on the job row, every execution would overwrite the last
one and two workers would fight over one row. One row per execution gives history, a natural unit for
locking, and a place for the unique key `(job_id, scheduled_time)`.

### Interview questions
1. **Why `ddl-auto: validate` instead of `update`?**
   Flyway owns the schema with versioned SQL files that are reviewed and repeatable. `validate` only
   checks the entities match; `update` would silently change production tables.
2. **What does `@Transactional` on `createJob` guarantee?**
   Both inserts commit together or roll back together, so there is never a one-time job without its run.
3. **Why return DTOs (`JobResponse`) instead of the entity?**
   The API shape stays stable when the table changes, internal fields don't leak, and Jackson never
   touches lazy JPA proxies.

---

## Stage 2: workers, safe claiming, handlers, thread pool

### Key classes

| Class | What it does, simply |
|---|---|
| `RunStore.claim` | One SQL statement that picks due runs, locks them, and marks them `RUNNING` for this worker. |
| `Worker` | Three threads in one: a poller (claims work), a bounded pool (executes it), a heartbeat (renews leases). |
| `RunExecutor` | Runs one claimed run on a pool thread and saves the outcome. No transaction is open while the handler works. |
| `JobHandler` | Interface: one class per job type. `HandlerRegistry` maps type → handler and fails at startup if one is missing. |
| `LogMessageHandler` | Logs `payload.message`; optional `sleepMs` simulates slow work for the crash demo. |
| `HttpCallHandler` | Calls an allowed host only, with timeouts and no redirects; sends `Idempotency-Key`. |

### How claiming works (`RunStore.CLAIM_SQL`)
```
UPDATE job_runs ... SET status='RUNNING', worker_id=?, claim_number=claim_number+1, lease_until=now+30s
WHERE id IN (SELECT id ... WHERE due ... ORDER BY run_at LIMIT n FOR UPDATE SKIP LOCKED)
RETURNING ...
```
* `FOR UPDATE` locks the selected rows until this short transaction commits.
* `SKIP LOCKED` makes a second worker skip rows that are already locked instead of waiting.
  So two workers running this at the same moment get **different** rows.
* After commit the rows say `RUNNING` with a valid lease, so no one else's query sees them as due.
* The transaction ends right here. The handler runs afterwards, outside any transaction (rule 3), so a
  slow HTTP call never holds a database lock or connection.

### The bounded pool
`ThreadPoolExecutor(n, n, ..., ArrayBlockingQueue(n), AbortPolicy)` plus a `Semaphore(n)`. The poller
asks for at most as many runs as there are free permits, so the worker never claims more work than it
can start. Claiming extra work would leave runs sitting `RUNNING` in memory while their lease ticks.

### Interview questions
1. **What happens without `SKIP LOCKED`?** The second worker blocks until the first commits, then sees
   the rows are no longer due and gets nothing: correct but slow, workers queue up behind each other.
   With plain `SELECT` (no `FOR UPDATE`) both could read the same row and both run it.
2. **Why not run the handler inside the claim transaction?** Locks and a DB connection would be held
   for the whole job (seconds or minutes); the pool of connections runs out and other workers stall.
   A crash mid-job would also roll back the claim silently.
3. **Why a fixed-size pool instead of `newCachedThreadPool`?** A cached pool creates a thread per task
   without limit; under a burst of 10,000 due runs it would exhaust memory. A bounded pool gives
   back-pressure.

---

## Stage 3: leases, heartbeat, crash recovery, retries

### Key ideas
* **Lease:** `lease_until = now + 30 s` at claim time. The heartbeat (`Worker.renewLeases`, every 10 s)
  pushes it forward while the handler is still running.
* **Crash recovery:** the claim query also treats `RUNNING AND lease_until < now` as due. If a worker
  dies, its heartbeat stops, the lease expires, and another worker claims the run (with
  `claim_number + 1`).
* **Fencing (rule 5):** every write after the claim ends with
  `WHERE id=? AND worker_id=? AND claim_number=? AND status='RUNNING'`. If the run was reclaimed, the
  old worker's update matches 0 rows and its result is discarded (`RunExecutor.stale`).
* **Retries (`RetryPolicy`):** delay ≈ base × 2^(attempt-1), capped, with "equal jitter": half fixed,
  half random. Without jitter, 500 runs that failed together retry together and fail together again.
* **DEAD:** when `attempt >= maxAttempts` the run becomes `DEAD`; only `POST /api/runs/{id}/retry`
  revives it. A run reclaimed after its last attempt crashed (`attempt > maxAttempts`) goes straight to
  `DEAD`.

### At-least-once and idempotency
If a worker finishes the work but crashes before saving `SUCCESS`, the run is reclaimed and executed
again. That is **at-least-once** delivery. Exactly-once is impossible without the receiver's help, so
each run carries a stable key, `job-<jobId>-<scheduledEpochMs>`, identical on every attempt. An HTTP
target can store keys it has seen and ignore repeats.

### Interview questions
1. **Why is the claim number needed if we already store the worker ID?** A worker could lose a run and
   later reclaim the *same* run (same worker ID). The claim number increases on every claim, so even
   the same worker's older attempt is rejected.
2. **What if the heartbeat thread is slow and the lease expires while the job is still running?**
   Another worker reclaims and runs it too (a duplicate execution). When the first one finishes, its
   save is rejected by the fence. Correctness holds; the cost is one repeated execution, which is why
   the lease (30 s) is three times the heartbeat interval (10 s).
3. **Why exponential backoff with jitter rather than a fixed delay?** Exponential backoff gives a
   failing dependency time to recover; jitter spreads retries so they don't arrive as a synchronized
   wave (the "thundering herd").

---

## Stage 4: cron, pause and resume

### Key classes
* `CronSchedule`: wraps Spring's `CronExpression` (6 fields, with seconds). `nextAfter` evaluates the
  cron in the job's own zone, then converts to UTC (`Instant`). "02:00 Asia/Kolkata" stays 02:00 local
  time, including across daylight-saving changes in zones that have them.
* `CronPlanner` (every 5 s on every instance): locks due cron jobs with `FOR UPDATE SKIP LOCKED`,
  inserts runs for fire times up to 1 minute ahead with `ON CONFLICT (job_id, scheduled_time) DO
  NOTHING`, then advances `jobs.next_fire_at`. Fire times missed by more than 1 minute (e.g. all
  workers were down) are skipped instead of replayed as a burst.
* Pause sets `jobs.paused = true`: the claim query and the planner both ignore paused jobs. Resume
  sets the next fire time after *now*, so fire times missed while paused are skipped.
* `CronPlanner.planDueJobs` uses `TransactionTemplate`, not `@Transactional`, because it is called
  from inside the same class: Spring's `@Transactional` proxy is bypassed on `this.method()` calls.

### Interview questions
1. **Three instances all run the planner. How do you avoid three runs per fire time?** Two layers:
   `SKIP LOCKED` so only one planner works on a job at a time, and the unique constraint with
   `ON CONFLICT DO NOTHING` so even a race can't insert a duplicate.
2. **Why store times in UTC but keep a time zone per job?** UTC instants compare and sort correctly
   everywhere. The zone is needed only to answer "when is the next 02:00 for *this* user".
3. **What does pausing do to a run that is already executing?** Nothing: it finishes. Pause only stops
   new claims and new cron runs.

---

## Stage 5: security, metrics, Docker, CI

* `ApiKeyFilter`: a servlet filter on `/api/**`. Compares the `X-API-Key` header with
  `MessageDigest.isEqual` (constant time). The app refuses to start without a key of 16+ characters,
  so it can't be deployed open by accident.
* `WorkerMetrics`: Micrometer counters and a timer, exposed at `/actuator/prometheus`.
* `Dockerfile`: two stages. The JDK stage builds the jar; the small JRE stage runs it as a non-root
  user. `ENTRYPOINT` in exec form makes Java PID 1, so `docker stop` (SIGTERM) triggers graceful
  shutdown.
* `compose.yaml`: Postgres plus three identical instances on ports 8081–8083.
* `.github/workflows/ci.yml`: `./mvnw verify` (unit + Testcontainers tests) and a Docker build on
  every push.

### Interview questions
1. **Why a constant-time comparison for the API key?** `String.equals` returns at the first different
   character, so response time leaks how many leading characters were right.
2. **What does graceful shutdown do here?** `Worker.stop()` stops claiming, waits up to 20 s for running
   handlers while still heartbeating, then interrupts what's left. Interrupted runs are saved as failed
   attempts, or recovered by another worker when their lease expires.
3. **Why Testcontainers instead of H2 for tests?** `FOR UPDATE SKIP LOCKED`, `ON CONFLICT`, `JSONB`
   and `TIMESTAMPTZ` are PostgreSQL features; testing them against a different database proves nothing.

---

## Stage 6: crash demo

`demo/crash-demo.ps1` creates N jobs, kills `worker2` with SIGKILL while it has runs in flight, waits
until everything settles and reports from the database:

* **completed**: runs in `SUCCESS`;
* **lost**: runs still `SCHEDULED`/`RUNNING` at the end (should be 0: every lease expired and was recovered);
* **repeated**: runs with `attempt > 1`, i.e. whose handler started more than once. These are the runs
  worker2 had in flight when it died: at-least-once delivery in action.

The measured numbers are in the README, next to the command that produced them: in the recorded run,
1000 of 1000 runs completed, 0 were lost, and the 4 runs worker2 had in flight were the 4 repeated ones.

### Interview questions
1. **Why SIGKILL and not SIGTERM?** SIGTERM triggers graceful shutdown and the worker finishes cleanly;
   SIGKILL is a real crash with no final heartbeat and no result saved, which is what recovery must handle.
2. **Why are some runs "repeated" and is that a bug?** No. Those runs were mid-execution on the killed
   worker; nobody knows whether the work finished, so they are run again. That's at-least-once, and the
   idempotency key lets the receiver deduplicate.
3. **How long does recovery take?** Up to one lease duration (30 s) after the last heartbeat, plus one
   poll interval (1 s).

---

## Things to try yourself

Small changes that test your understanding (each touches one or two files):

1. Add `GET /api/runs?status=DEAD` with pagination (new repository method `findByStatus`).
2. In `HttpCallHandler`, add an `X-TaskRelay-Signature` header: an HMAC-SHA256 of the body with a
   secret from configuration, so receivers can verify the call came from TaskRelay.
3. Add a third handler type, e.g. `NOOP`, and see which classes must change (enum, handler, tests).
4. Write a unit test for `RunExecutor` with Mockito: a handler that throws on attempt 1 must call
   `markRetry`, never `markSuccess`.
