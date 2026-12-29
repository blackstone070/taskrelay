package com.taskrelay.worker;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

class RetryPolicyTest {

    private final RetryPolicy policy =
            new RetryPolicy(Duration.ofSeconds(2), Duration.ofMinutes(5), new Random(42)); // seeded: repeatable

    @Test
    void delayGrowsExponentiallyWithinJitterBounds() {
        for (int attempt = 1; attempt <= 6; attempt++) {
            long exponentialMs = 2000L << (attempt - 1);       // 2 s, 4 s, 8 s, ...
            Duration delay = policy.delayAfter(attempt);
            assertThat(delay.toMillis()).isBetween(exponentialMs / 2, exponentialMs);
        }
    }

    @Test
    void delayIsCappedAtMax() {
        for (int attempt = 10; attempt <= 100; attempt += 10) {
            assertThat(policy.delayAfter(attempt)).isLessThanOrEqualTo(Duration.ofMinutes(5));
        }
    }

    @Test
    void jitterActuallyVaries() {
        long distinct = java.util.stream.IntStream.range(0, 50)
                .mapToObj(i -> policy.delayAfter(4)).distinct().count();
        assertThat(distinct).isGreaterThan(1);
    }
}
