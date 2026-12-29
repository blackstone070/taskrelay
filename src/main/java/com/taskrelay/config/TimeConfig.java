package com.taskrelay.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

@Configuration
public class TimeConfig {

    /**
     * All "now" values come from this Clock, always in UTC (rule 9).
     * Tests replace it with Clock.fixed(...) so time-based logic is predictable.
     */
    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
