package com.taskrelay.worker;

import java.time.Duration;
import java.util.random.RandomGenerator;

/**
 * Rule 6: exponential backoff with random jitter.
 *
 * attempt 1 failed -> about base, attempt 2 -> about 2*base, attempt 3 -> about 4*base, ... capped at max.
 * The jitter ("equal jitter") keeps half of the delay fixed and randomises the other half, so many runs
 * that failed together (say, the target server was down) don't all retry at the same instant.
 */
public class RetryPolicy {

    private final Duration base;
    private final Duration max;
    private final RandomGenerator random;

    public RetryPolicy(Duration base, Duration max, RandomGenerator random) {
        this.base = base;
        this.max = max;
        this.random = random;
    }

    /** Delay before the next attempt, after {@code failedAttempt} (1-based) has failed. */
    public Duration delayAfter(int failedAttempt) {
        long baseMs = base.toMillis();
        long maxMs = max.toMillis();
        int shift = Math.min(Math.max(failedAttempt - 1, 0), 30); // cap the shift so the long can't overflow
        long exponentialMs = Math.min(maxMs, baseMs << shift);
        long half = exponentialMs / 2;
        long jitter = half == 0 ? 0 : random.nextLong(half + 1); // 0..half inclusive
        return Duration.ofMillis(half + jitter);
    }
}
