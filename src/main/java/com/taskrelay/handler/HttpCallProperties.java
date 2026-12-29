package com.taskrelay.handler;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;
import java.util.List;

/**
 * Settings under "taskrelay.http".
 *
 * @param allowedHosts   the ONLY hosts HTTP_CALL may contact (exact, case-insensitive). Empty = none.
 * @param connectTimeout max time to open the TCP connection
 * @param requestTimeout max time for the whole request/response
 */
@ConfigurationProperties("taskrelay.http")
public record HttpCallProperties(
        @DefaultValue List<String> allowedHosts,
        @DefaultValue("3s") Duration connectTimeout,
        @DefaultValue("10s") Duration requestTimeout
) {
}
