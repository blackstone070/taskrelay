<#
Quick local tour of TaskRelay. Needs Docker Desktop running.

  1. Starts Postgres + 3 workers (docker compose) and waits until they are healthy.
  2. Creates a one-time LOG_MESSAGE job that is due now, and a cron job that fires every 10 seconds.
  3. Prints the runs as workers pick them up, then pauses the cron job.

Usage (from the project root):
  powershell -ExecutionPolicy Bypass -File demo\try-it.ps1
Stop everything afterwards with:  docker compose down
#>
param(
    [string]$ApiKey = 'local-demo-key-change-me',
    [string]$BaseUrl = 'http://localhost:8081'
)

$ErrorActionPreference = 'Stop'
Set-Location (Split-Path -Parent $PSScriptRoot)
$env:TASKRELAY_API_KEY = $ApiKey
$headers = @{ 'X-API-Key' = $ApiKey }

function Show-Runs([long]$jobId, [string]$label) {
    $page = Invoke-RestMethod "$BaseUrl/api/jobs/$jobId/runs?size=100" -Headers $headers
    # Cron runs are planned up to 1 minute ahead; show only the ones a worker has picked up.
    $picked = @($page.content | Where-Object { $_.status -ne 'SCHEDULED' })
    $planned = $page.content.Count - $picked.Count
    Write-Host "   $label - $($picked.Count) run(s) executed, $planned planned ahead:"
    foreach ($r in $picked | Select-Object -First 6) {
        Write-Host ("     run {0,-4} {1,-9} attempt={2} worker={3} scheduled={4}" -f $r.id, $r.status, $r.attempt, $r.workerId, $r.scheduledTime)
    }
}

Write-Host "== Starting Postgres + 3 workers (first build takes a few minutes)"
docker compose up -d --build
if ($LASTEXITCODE -ne 0) { throw 'docker compose up failed - is Docker Desktop running?' }

foreach ($port in 8081, 8082, 8083) {
    $deadline = (Get-Date).AddMinutes(5)
    while ($true) {
        try { if ((Invoke-RestMethod "http://localhost:$port/actuator/health" -TimeoutSec 3).status -eq 'UP') { break } } catch { }
        if ((Get-Date) -gt $deadline) { throw "instance on port $port did not become healthy; see: docker compose logs" }
        Start-Sleep -Seconds 2
    }
    Write-Host "   http://localhost:$port is UP"
}

$now = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ')

Write-Host "== Creating a one-time job due now"
$oneTime = Invoke-RestMethod -Method Post "$BaseUrl/api/jobs" -Headers $headers -ContentType 'application/json' -Body (@{
    name = 'try-it one-time'; type = 'LOG_MESSAGE'; scheduleType = 'ONE_TIME'; runAt = $now
    payload = @{ message = 'hello from try-it' }
} | ConvertTo-Json)
Write-Host "   job $($oneTime.id) created"

Write-Host "== Creating a cron job: every 10 seconds, Asia/Kolkata time zone"
$cron = Invoke-RestMethod -Method Post "$BaseUrl/api/jobs" -Headers $headers -ContentType 'application/json' -Body (@{
    name = 'try-it cron'; type = 'LOG_MESSAGE'; scheduleType = 'CRON'
    cronExpression = '*/10 * * * * *'; timeZone = 'Asia/Kolkata'
    payload = @{ message = 'tick' }
} | ConvertTo-Json)
Write-Host "   job $($cron.id) created, next fire at $($cron.nextFireAt)"

Start-Sleep -Seconds 5
Show-Runs $oneTime.id 'one-time job'
Write-Host "== Waiting 30 s for a few cron fires"
Start-Sleep -Seconds 30
Show-Runs $cron.id 'cron job'

Write-Host "== Pausing the cron job"
Invoke-RestMethod -Method Post "$BaseUrl/api/jobs/$($cron.id)/pause" -Headers $headers | Out-Null
Write-Host "   paused. Resume with: POST $BaseUrl/api/jobs/$($cron.id)/resume"

Write-Host ""
Write-Host "Dashboard:   $BaseUrl/   (paste key: $ApiKey)"
Write-Host "Swagger UI:  $BaseUrl/swagger-ui.html   (Authorize with key: $ApiKey)"
Write-Host "Metrics:     $BaseUrl/actuator/prometheus"
Write-Host "Worker logs: docker compose logs -f worker1 worker2 worker3"
Write-Host "Stop:        docker compose down"
