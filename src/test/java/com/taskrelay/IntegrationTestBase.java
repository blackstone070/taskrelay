package com.taskrelay;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Shared setup for integration tests: one real PostgreSQL container for the whole test run
 * ("singleton container" pattern), so every test class reuses both the container and the cached
 * Spring context. Needs Docker.
 *
 * The background worker and cron scheduler are switched off; tests drive them directly,
 * passing explicit timestamps, so nothing depends on timing luck.
 */
@SpringBootTest(properties = {
        "taskrelay.worker.enabled=false",
        "taskrelay.cron.enabled=false",
        "taskrelay.security.api-key=" + IntegrationTestBase.API_KEY,
        "taskrelay.http.allowed-hosts=example.com"
})
public abstract class IntegrationTestBase {

    public static final String API_KEY = "test-api-key-0123456789";

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start(); // stopped automatically when the JVM exits
    }
}
