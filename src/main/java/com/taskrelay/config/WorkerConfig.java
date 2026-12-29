package com.taskrelay.config;

import com.taskrelay.worker.RetryPolicy;
import com.taskrelay.worker.WorkerProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.random.RandomGenerator;

@Configuration
public class WorkerConfig {

    @Bean
    public RetryPolicy retryPolicy(WorkerProperties props) {
        return new RetryPolicy(props.retryBaseDelay(), props.retryMaxDelay(), RandomGenerator.getDefault());
    }
}
