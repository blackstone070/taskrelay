package com.taskrelay.handler;

import com.taskrelay.job.JobType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * LOG_MESSAGE: writes payload.message to the log.
 * Optional payload.sleepMs (0-10000) simulates slow work, so the crash demo can kill a worker mid-run.
 */
@Component
public class LogMessageHandler implements JobHandler {

    private static final Logger log = LoggerFactory.getLogger(LogMessageHandler.class);
    static final long MAX_SLEEP_MS = 10_000;

    @Override
    public JobType type() {
        return JobType.LOG_MESSAGE;
    }

    @Override
    public void execute(JobContext context) throws InterruptedException {
        long sleepMs = Math.clamp(context.optionalLong("sleepMs", 0), 0, MAX_SLEEP_MS);
        if (sleepMs > 0) {
            Thread.sleep(sleepMs); // throws InterruptedException on shutdownNow(), which counts as a failed attempt
        }
        log.info("LOG_MESSAGE run={} key={} attempt={} message={}",
                context.runId(), context.idempotencyKey(), context.attempt(),
                context.optionalString("message", ""));
    }
}
