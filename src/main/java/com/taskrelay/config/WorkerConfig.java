package com.taskrelay.config;

import com.taskrelay.worker.RetryPolicy;
import com.taskrelay.worker.WorkerProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Random;

@Configuration
public class WorkerConfig {

    /**
     * java.util.Random: thread-safe (pool threads share it) and always in java.base.
     * (RandomGenerator.getDefault() needs the jdk.random module, which slim JRE images may leave out.)
     */
    @Bean
    public RetryPolicy retryPolicy(WorkerProperties props) {
        return new RetryPolicy(props.retryBaseDelay(), props.retryMaxDelay(), new Random());
    }
}
