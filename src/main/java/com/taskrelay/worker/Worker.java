package com.taskrelay.worker;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The background worker. Three moving parts:
 *  1. a poller thread that claims as many due runs as there are free pool threads;
 *  2. a bounded pool of {@code threads} threads that execute them (rule 10);
 *  3. a heartbeat thread that renews the lease of every run still executing (rule 4).
 *
 * SmartLifecycle lets Spring call start() after the app is ready and stop() on shutdown,
 * while the database connection pool is still open.
 */
@Component
public class Worker implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(Worker.class);

    private final WorkerProperties props;
    private final RunStore store;
    private final RunExecutor executor;
    private final WorkerMetrics metrics;
    private final Clock clock;
    private final String workerId;

    /** One permit per pool thread. Only the poller takes permits, so it never claims more than it can run. */
    private Semaphore freeSlots;
    private ThreadPoolExecutor pool;
    private ScheduledExecutorService poller;
    private ScheduledExecutorService heartbeat;
    private final Map<Long, ClaimedRun> inFlight = new ConcurrentHashMap<>();
    private volatile boolean running;

    public Worker(WorkerProperties props, RunStore store, RunExecutor executor,
                  WorkerMetrics metrics, Clock clock, WorkerIdentity identity) {
        this.props = props;
        this.store = store;
        this.executor = executor;
        this.metrics = metrics;
        this.clock = clock;
        this.workerId = identity.id();
    }

    @Override
    public void start() {
        if (!props.enabled()) {
            log.info("Worker disabled (taskrelay.worker.enabled=false)");
            return;
        }
        int n = props.threads();
        freeSlots = new Semaphore(n);
        // Fixed size + a queue of the same size: work beyond that is rejected instead of piling up.
        pool = new ThreadPoolExecutor(n, n, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(n), namedThreads("run-"), new ThreadPoolExecutor.AbortPolicy());
        poller = Executors.newSingleThreadScheduledExecutor(namedThreads("poller-"));
        heartbeat = Executors.newSingleThreadScheduledExecutor(namedThreads("heartbeat-"));

        running = true;
        poller.scheduleWithFixedDelay(this::pollOnce, 0, props.pollInterval().toMillis(), TimeUnit.MILLISECONDS);
        heartbeat.scheduleAtFixedRate(this::renewLeases, props.heartbeatInterval().toMillis(),
                props.heartbeatInterval().toMillis(), TimeUnit.MILLISECONDS);
        log.info("Worker {} started with {} threads", workerId, n);
    }

    void pollOnce() {
        // An exception escaping here would silently cancel the scheduled poll, so catch everything.
        try {
            if (!running) {
                return;
            }
            int free = freeSlots.availablePermits();
            if (free == 0) {
                return;
            }
            List<ClaimedRun> claimed = store.claim(workerId, clock.instant(), props.leaseDuration(), free);
            metrics.claimed(claimed.size());
            for (ClaimedRun run : claimed) {
                freeSlots.acquireUninterruptibly();
                inFlight.put(run.runId(), run);
                metrics.started();
                pool.execute(() -> {
                    try {
                        executor.execute(run);
                    } finally {
                        inFlight.remove(run.runId());
                        metrics.finished();
                        freeSlots.release();
                    }
                });
            }
        } catch (Exception e) {
            log.error("Poll failed; will try again", e);
        }
    }

    void renewLeases() {
        try {
            for (ClaimedRun run : inFlight.values()) {
                if (!store.renewLease(run, clock.instant(), props.leaseDuration())) {
                    metrics.lostLease();
                    log.warn("Lost lease on run {} (claim {}); its result will be rejected", run.runId(), run.claimNumber());
                }
            }
        } catch (Exception e) {
            log.error("Heartbeat failed; will try again", e);
        }
    }

    /**
     * Graceful shutdown: stop claiming, let running work finish within shutdownGrace while still
     * heartbeating, then interrupt whatever is left. An interrupted run is saved as a failed attempt
     * (and retried later); if even that save fails, its lease expires and another worker recovers it.
     */
    @Override
    public void stop() {
        if (!running) {
            return;
        }
        running = false;
        log.info("Worker {} stopping; waiting up to {} for {} run(s)", workerId, props.shutdownGrace(), inFlight.size());
        poller.shutdown();
        pool.shutdown();
        try {
            if (!pool.awaitTermination(props.shutdownGrace().toMillis(), TimeUnit.MILLISECONDS)) {
                log.warn("Grace period over; interrupting {} run(s)", inFlight.size());
                pool.shutdownNow();
                pool.awaitTermination(5, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            pool.shutdownNow();
            Thread.currentThread().interrupt();
        } finally {
            heartbeat.shutdownNow();
        }
        log.info("Worker {} stopped", workerId);
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    public String workerId() {
        return workerId;
    }

    private static java.util.concurrent.ThreadFactory namedThreads(String prefix) {
        AtomicInteger counter = new AtomicInteger();
        return r -> {
            Thread t = new Thread(r, "worker-" + prefix + counter.incrementAndGet());
            t.setDaemon(false);
            return t;
        };
    }
}
