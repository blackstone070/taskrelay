package com.taskrelay.worker;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Prometheus metrics (scraped from /actuator/prometheus). Names become e.g. taskrelay_runs_claimed_total.
 * These are counts this process observed; nothing here is a benchmark.
 */
@Component
public class WorkerMetrics {

    private final Counter claimed;
    private final Counter succeeded;
    private final Counter retried;
    private final Counter dead;
    private final Counter staleResults;
    private final Counter lostLeases;
    private final Timer duration;
    private final AtomicInteger inFlight = new AtomicInteger();

    public WorkerMetrics(MeterRegistry registry) {
        claimed = Counter.builder("taskrelay.runs.claimed").description("Runs claimed by this worker").register(registry);
        succeeded = outcome(registry, "success");
        retried = outcome(registry, "retry");
        dead = outcome(registry, "dead");
        staleResults = Counter.builder("taskrelay.runs.stale.results")
                .description("Results rejected because another worker had reclaimed the run").register(registry);
        lostLeases = Counter.builder("taskrelay.leases.lost")
                .description("Heartbeats that found the run no longer owned by this worker").register(registry);
        duration = Timer.builder("taskrelay.run.duration").description("Handler execution time").register(registry);
        registry.gauge("taskrelay.runs.in.flight", inFlight);
    }

    private static Counter outcome(MeterRegistry registry, String outcome) {
        return Counter.builder("taskrelay.runs.completed").tag("outcome", outcome)
                .description("Finished attempts by outcome").register(registry);
    }

    public void claimed(int n) { claimed.increment(n); }
    public void succeeded() { succeeded.increment(); }
    public void retried() { retried.increment(); }
    public void dead() { dead.increment(); }
    public void staleResult() { staleResults.increment(); }
    public void lostLease() { lostLeases.increment(); }
    public void recordDuration(Duration d) { duration.record(d); }
    public void started() { inFlight.incrementAndGet(); }
    public void finished() { inFlight.decrementAndGet(); }
}
