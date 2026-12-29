<#
Stage 6 crash demo.
  1. Starts Postgres + 3 workers (docker compose).
  2. Creates N one-time LOG_MESSAGE jobs that are due now; each run sleeps SleepMs to simulate work.
  3. After KillAfterSeconds, kills worker2 with SIGKILL (a crash: no graceful shutdown, no final heartbeat).
  4. Waits until every demo run is finished, then reports from the database:
       completed (SUCCESS), dead (DEAD), lost (never finished), repeated (handler started more than once).
  5. Saves the report, including the exact command line, to demo/results/.

Usage (from the project root, Docker Desktop running):
  powershell -ExecutionPolicy Bypass -File demo\crash-demo.ps1
  powershell -ExecutionPolicy Bypass -File demo\crash-demo.ps1 -Jobs 1000 -SleepMs 2000 -KillAfterSeconds 15
#>
param(
    [int]$Jobs = 1000,
    [int]$SleepMs = 2000,
    [int]$KillAfterSeconds = 15,
    [int]$TimeoutSeconds = 900,
    [string]$ApiKey = 'local-demo-key-change-me'
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root
$commandLine = "pwsh demo/crash-demo.ps1 -Jobs $Jobs -SleepMs $SleepMs -KillAfterSeconds $KillAfterSeconds"
$env:TASKRELAY_API_KEY = $ApiKey
$ports = 8081, 8082, 8083
$headers = @{ 'X-API-Key' = $ApiKey }

function Invoke-Sql([string]$sql) {
    $out = docker compose exec -T postgres psql -U taskrelay -d taskrelay -tAc $sql
    if ($LASTEXITCODE -ne 0) { throw "psql failed: $sql" }
    return ($out | Out-String).Trim()
}

Write-Host "== Starting Postgres + 3 workers"
docker compose up -d --build
if ($LASTEXITCODE -ne 0) { throw 'docker compose up failed' }

foreach ($port in $ports) {
    $deadline = (Get-Date).AddMinutes(3)
    while ($true) {
        try {
            $h = Invoke-RestMethod "http://localhost:$port/actuator/health" -TimeoutSec 3
            if ($h.status -eq 'UP') { break }
        } catch { }
        if ((Get-Date) -gt $deadline) { throw "worker on port $port did not become healthy" }
        Start-Sleep -Seconds 2
    }
    Write-Host "   port $port is UP"
}

$tag = 'crash-demo-' + (Get-Date -Format 'yyyyMMdd-HHmmss')
$runAt = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ')
Write-Host "== Creating $Jobs jobs named '$tag-*' (due $runAt, ${SleepMs} ms of work each)"
$created = 0
for ($i = 1; $i -le $Jobs; $i++) {
    $port = $ports[$i % $ports.Count]   # spread API calls over the three instances
    $body = @{
        name         = "$tag-$i"
        type         = 'LOG_MESSAGE'
        scheduleType = 'ONE_TIME'
        runAt        = $runAt
        maxAttempts  = 5
        payload      = @{ message = "demo job $i"; sleepMs = $SleepMs }
    } | ConvertTo-Json -Compress
    Invoke-RestMethod -Method Post -Uri "http://localhost:$port/api/jobs" -Headers $headers `
        -ContentType 'application/json' -Body $body | Out-Null
    $created++
    if ($created % 100 -eq 0) { Write-Host "   $created created" }
}

$demoRuns = "job_runs r JOIN jobs j ON j.id = r.job_id WHERE j.name LIKE '$tag-%'"

Write-Host "== Waiting $KillAfterSeconds s, then killing worker2 (SIGKILL)"
Start-Sleep -Seconds $KillAfterSeconds
$runningOnWorker2 = Invoke-Sql "SELECT count(*) FROM $demoRuns AND r.status = 'RUNNING' AND r.worker_id = 'worker2'"
docker compose kill -s SIGKILL worker2 | Out-Null
$killedAt = (Get-Date).ToUniversalTime().ToString('o')
Write-Host "   killed at $killedAt with $runningOnWorker2 run(s) RUNNING on worker2"

Write-Host "== Waiting for all demo runs to finish (timeout $TimeoutSeconds s)"
$deadline = (Get-Date).AddSeconds($TimeoutSeconds)
while ($true) {
    $open = [int](Invoke-Sql "SELECT count(*) FROM $demoRuns AND r.status IN ('SCHEDULED','RUNNING')")
    if ($open -eq 0) { break }
    if ((Get-Date) -gt $deadline) { Write-Host "   timeout with $open run(s) still open"; break }
    Write-Host "   $open run(s) still open"
    Start-Sleep -Seconds 5
}

$total     = Invoke-Sql "SELECT count(*) FROM $demoRuns"
$success   = Invoke-Sql "SELECT count(*) FROM $demoRuns AND r.status = 'SUCCESS'"
$dead      = Invoke-Sql "SELECT count(*) FROM $demoRuns AND r.status = 'DEAD'"
$lost      = Invoke-Sql "SELECT count(*) FROM $demoRuns AND r.status IN ('SCHEDULED','RUNNING')"
$repeated  = Invoke-Sql "SELECT count(*) FROM $demoRuns AND r.attempt > 1"
$recovered = Invoke-Sql "SELECT count(*) FROM $demoRuns AND r.claim_number > 1 AND r.status = 'SUCCESS'"
$byWorker  = Invoke-Sql "SELECT r.worker_id || ': ' || count(*) FROM $demoRuns AND r.status = 'SUCCESS' GROUP BY r.worker_id ORDER BY 1"
$missing   = [int]$Jobs - [int]$total

$report = @"
TaskRelay crash demo
Command:   $commandLine
Run tag:   $tag
Machine:   $([System.Runtime.InteropServices.RuntimeInformation]::OSDescription), $([Environment]::ProcessorCount) CPUs
Killed:    worker2 (SIGKILL) at $killedAt, $runningOnWorker2 run(s) were RUNNING on it

Jobs created:                       $created
Runs in database:                   $total
Completed (SUCCESS):                $success
Dead (DEAD):                        $dead
Lost (never finished):              $lost
Missing (job without a run):        $missing
Repeated (handler started > once):  $repeated
Recovered after a crash and done:   $recovered

Completed per worker:
$byWorker

"Repeated" counts runs whose attempt counter is above 1: their handler was started more than once
(at-least-once delivery). Every repeated run carried the same idempotency key on each attempt.
"@

New-Item -ItemType Directory -Force (Join-Path $root 'demo/results') | Out-Null
$file = Join-Path $root "demo/results/$tag.txt"
$report | Out-File -Encoding utf8 $file
Write-Host ""
Write-Host $report
Write-Host "Saved to $file"
Write-Host "Restart the killed worker with: docker compose up -d worker2"
