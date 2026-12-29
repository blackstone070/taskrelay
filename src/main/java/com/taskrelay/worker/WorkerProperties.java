package com.taskrelay.worker;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Settings under "taskrelay.worker" in application.yml. A record, so it is immutable once Spring binds it.
 *
 * @param enabled           turn the background worker on or off (tests turn it off)
 * @param id                worker id; blank means "hostname + random suffix"
 * @param threads           size of the bounded thread pool (rule 10)
 * @param pollInterval      pause between polls for due runs
 * @param leaseDuration     how long a claim is valid without a heartbeat (rule 4)
 * @param heartbeatInterval how often leases of in-flight runs are renewed; must be well below leaseDuration
 * @param shutdownGrace     how long to wait for in-flight runs on shutdown
 * @param retryBaseDelay    first retry delay; doubles each attempt (rule 6)
 * @param retryMaxDelay     cap on the retry delay
 */
@ConfigurationProperties("taskrelay.worker")
public record WorkerProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("") String id,
        @DefaultValue("4") int threads,
        @DefaultValue("1s") Duration pollInterval,
        @DefaultValue("30s") Duration leaseDuration,
        @DefaultValue("10s") Duration heartbeatInterval,
        @DefaultValue("20s") Duration shutdownGrace,
        @DefaultValue("2s") Duration retryBaseDelay,
        @DefaultValue("5m") Duration retryMaxDelay
) {
}
