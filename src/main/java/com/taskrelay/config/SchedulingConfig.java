package com.taskrelay.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Turns on @Scheduled (used by CronPlanner). Tests switch it off and call the planner directly. */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "taskrelay.cron.enabled", havingValue = "true", matchIfMissing = true)
public class SchedulingConfig {
}
