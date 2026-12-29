# TaskRelay

A distributed job scheduler. Users create one-time or cron jobs over a REST API; several identical
workers share the work through PostgreSQL. If a worker crashes, another one recovers its jobs.

Live dashboard: https://taskrelay-g5mi.onrender.com (Render free plan: first request after idle takes ~1 min; the dashboard asks for the API key).
API docs: https://taskrelay-g5mi.onrender.com/swagger-ui.html

Stack: Java 21, Spring Boot 4.2, Spring Data JPA + JdbcClient, PostgreSQL 17, Flyway, JUnit 5, Mockito,
Testcontainers, Docker Compose, GitHub Actions, springdoc OpenAPI, Actuator + Prometheus.
No Kafka, Redis or Kubernetes: PostgreSQL row locks do the coordination.

## How it works

```
             POST /api/jobs                       every worker, every 1 s
 client ───────────────────► jobs ──┐       ┌──────────────────────────────────┐
                                    │       │ 1. claim due runs (short tx,     │
              CronPlanner (5 s) ────┼──► job_runs   FOR UPDATE SKIP LOCKED)    │
              ONE_TIME: on create ──┘       │ 2. execute on bounded pool (no tx)│
                                            │ 3. heartbeat renews 30 s lease    │
                                            │ 4. save result only if            │
                                            │    (worker_id, claim_number) match│
                                            └──────────────────────────────────┘
```

* **jobs** hold the definition; **job_runs** hold one row per execution slot (`UNIQUE (job_id, scheduled_time)`).
* Run states: `SCHEDULED → RUNNING → SUCCESS`, or on failure back to `SCHEDULED` with a later `run_at`
  (exponential backoff + jitter), or `DEAD` after `maxAttempts`.
* Claiming stamps `worker_id`, increments `claim_number` and sets `lease_until = now + 30 s`.
  A run whose lease expired (its worker crashed) is due again and another worker reclaims it.
* Every write after the claim has `WHERE worker_id = ? AND claim_number = ?`, so a slow old worker
  cannot overwrite the result of the worker that reclaimed the run.
* Delivery is at-least-once. Each run has a stable idempotency key (`job-<jobId>-<scheduledEpochMs>`),
  sent to HTTP targets as the `Idempotency-Key` header.
* Times are stored in UTC (`TIMESTAMPTZ`); each cron job is evaluated in its own `timeZone`.

New to the code? Start with [docs/LEARNING.md](docs/LEARNING.md): every part explained simply, stage by
stage, with interview questions and answers.

Code map:

| Package | What |
|---|---|
| `api` | REST controllers and DTOs |
| `service` | `JobService`: create/get/list/pause/resume, runs, retry |
| `job` | JPA entities, repositories, `CronSchedule` |
| `worker` | `Worker` (poller + pool + heartbeat), `RunStore` (all claim/lease SQL), `RunExecutor`, `RetryPolicy`, metrics |
| `cron` | `CronPlanner`: turns cron schedules into `job_runs` |
| `handler` | `JobHandler` + `LOG_MESSAGE`, `HTTP_CALL` (host allowlist, timeouts, no redirects) |
| `security` | `ApiKeyFilter`: `X-API-Key` header on `/api/**` |
| `error` | One error format for every endpoint |

## Run it

Needs Docker Desktop (Java 21 only if you want to build or test outside Docker).

**Quickest: one script.** Starts everything, creates a one-time job and a cron job, shows the runs:

```powershell
powershell -ExecutionPolicy Bypass -File demo\try-it.ps1
```

Or start the stack yourself:

```powershell
docker compose up -d --build
```

Stop it with `docker compose down` (add `-v` to also delete the database).

This starts PostgreSQL and three identical instances (API + worker each) on ports 8081, 8082 and 8083.
The demo API key is `local-demo-key-change-me` (set `TASKRELAY_API_KEY` to change it).

* Dashboard: http://localhost:8081 (paste the key once; it is kept in your browser's localStorage)
* Swagger UI: http://localhost:8081/swagger-ui.html (click **Authorize**, paste the key)
* Health: http://localhost:8081/actuator/health
* Metrics: http://localhost:8081/actuator/prometheus (`taskrelay_runs_*`)

Run a single instance against the compose database instead:

```powershell
docker compose up -d postgres
$env:TASKRELAY_API_KEY = 'local-dev-key-0123456789'
.\mvnw.cmd spring-boot:run
```

### Example

```powershell
$h = @{ 'X-API-Key' = 'local-demo-key-change-me' }
$body = '{"name":"hello","type":"LOG_MESSAGE","scheduleType":"ONE_TIME","runAt":"2026-12-30T08:00:00Z","payload":{"message":"hi"}}'
Invoke-RestMethod -Method Post http://localhost:8081/api/jobs -Headers $h -ContentType 'application/json' -Body $body
```

Cron uses Spring's 6-field format (`second minute hour day month weekday`):

```json
{ "name": "nightly report", "type": "HTTP_CALL", "scheduleType": "CRON",
  "cronExpression": "0 0 2 * * *", "timeZone": "Asia/Kolkata", "maxAttempts": 5,
  "payload": { "url": "https://httpbin.org/post", "method": "POST", "body": "{}" } }
```

## Deploy to Render

`render.yaml` is a Render Blueprint: one Docker web service (API + worker) and one PostgreSQL database.

1. Render dashboard → **New** → **Blueprint** → connect GitHub and pick this repository → **Apply**.
2. When the deploy is live, open the service → **Environment** and copy `TASKRELAY_API_KEY`.
3. Open `https://<your-service>.onrender.com` and paste the key into the dashboard (or use `/swagger-ui.html` → **Authorize**).

On Render's free plan the service sleeps after about 15 minutes without HTTP traffic (the worker sleeps
with it), and the free database expires after 30 days. Runs that were due while it slept are picked
up on the next request that wakes it.

## Dashboard

`/` serves a small dashboard (`src/main/resources/static`: one HTML, one CSS, one JS file, no framework,
no build step). It calls the same `/api/**` endpoints with the `X-API-Key` header and refreshes every 3 s:
overview cards (jobs, runs per status), a workers table, a jobs table with Pause/Resume, a live runs table
with status filters and Retry for DEAD runs, and a form to create one-time or cron jobs.
All server data is written with `textContent`, never `innerHTML`, so a job named `<script>` stays text.

## API

All `/api/**` calls need the `X-API-Key` header.

| Method | Path | Notes |
|---|---|---|
| POST | `/api/jobs` | 201 + `Location`. 400 on invalid input, bad cron/zone, or host not allowed |
| GET | `/api/jobs?page=0&size=20` | Newest first, `size` ≤ 100 |
| GET | `/api/jobs/{id}` | 404 if missing |
| POST | `/api/jobs/{id}/pause` | Stops new claims (and cron planning). Idempotent |
| POST | `/api/jobs/{id}/resume` | Cron jobs skip fire times missed while paused |
| GET | `/api/jobs/{id}/runs?page=0&size=20` | Executions, newest first |
| POST | `/api/runs/{id}/retry` | DEAD runs only (409 otherwise); resets attempts |
| GET | `/api/runs?status=DEAD&size=25` | Runs of all jobs, most recently changed first; `status` optional |
| GET | `/api/stats` | Job counts, run counts per status, per-worker activity (feeds the dashboard) |

Every error has the same shape:

```json
{ "timestamp": "...", "status": 400, "error": "Bad Request",
  "message": "Request validation failed", "path": "/api/jobs",
  "fieldErrors": [ { "field": "name", "message": "must not be blank" } ] }
```

## Tests

```powershell
.\mvnw.cmd test      # unit tests (no Docker)
.\mvnw.cmd verify    # unit + integration tests (needs Docker for Testcontainers)
```

The integration tests in `WorkerIT` cover the required guarantees against real PostgreSQL:

* two workers never claim the same run while its lease is valid (200 runs, two concurrent claimers);
* an expired lease is recovered by another worker;
* a worker with an old claim cannot save its result;
* retries stop at the maximum and the run becomes `DEAD`.

## Crash demo (Stage 6)

```powershell
powershell -ExecutionPolicy Bypass -File demo\crash-demo.ps1 -Jobs 1000 -SleepMs 2000 -KillAfterSeconds 15
```

Creates 1,000 jobs, kills `worker2` with SIGKILL mid-run, waits for everything to finish and reports
completed, dead, lost and repeated runs. The report is saved under `demo/results/` with the command used.

## Measured results

Only numbers copied from a report in `demo/results/`, next to the command that produced them.

### Crash demo, 2026-12-29

Command: `pwsh demo/crash-demo.ps1 -Jobs 1000 -SleepMs 2000 -KillAfterSeconds 15`
Ran in GitHub Actions (workflow **Crash demo**, run
[52519979694](https://github.com/blackstone070/taskrelay/actions/runs/52519979694)) on an Ubuntu runner
with 4 CPUs; Postgres and the 3 workers shared that one machine through Docker Compose.
Full report: [demo/results/crash-demo-20261229-122616.txt](demo/results/crash-demo-20261229-122616.txt)

worker2 was killed with SIGKILL while 4 of its runs were `RUNNING`.

| | Runs |
|---|---|
| Jobs created | 1000 |
| Completed (`SUCCESS`) | 1000 |
| Dead | 0 |
| Lost (never finished) | 0 |
| Repeated (handler started more than once) | 4 |
| Completed by worker1 / worker2 / worker3 | 480 / 42 / 478 |

The 4 repeated runs are the 4 that worker2 had in flight: their leases expired and other workers ran
them again, with the same idempotency key (at-least-once delivery). This is one run on one machine,
not a benchmark; it shows correctness, not throughput.

To reproduce: GitHub → Actions → **Crash demo** → Run workflow, or run the command above locally.
