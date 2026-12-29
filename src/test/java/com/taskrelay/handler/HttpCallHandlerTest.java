package com.taskrelay.handler;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HttpCallHandlerTest {

    private final HttpCallHandler handler = new HttpCallHandler(
            new HttpCallProperties(List.of("api.example.com"), Duration.ofSeconds(1), Duration.ofSeconds(2)));

    @Test
    void allowedHostPasses() {
        assertThat(handler.validateTarget(Map.of("url", "https://API.example.com/hook", "method", "post")))
                .hasHost("API.example.com");
    }

    @Test
    void hostNotInAllowlistIsRejected() {
        assertThatThrownBy(() -> handler.validateTarget(Map.of("url", "http://localhost:8080/actuator")))
                .hasMessageContaining("not in taskrelay.http.allowed-hosts");
        assertThatThrownBy(() -> handler.validateTarget(Map.of("url", "https://api.example.com.evil.net/")))
                .hasMessageContaining("not in taskrelay.http.allowed-hosts");
    }

    @Test
    void onlyHttpAndHttpsSchemes() {
        assertThatThrownBy(() -> handler.validateTarget(Map.of("url", "file:///etc/passwd")))
                .hasMessageContaining("http or https");
    }

    @Test
    void unknownMethodIsRejected() {
        assertThatThrownBy(() -> handler.validateTarget(Map.of("url", "https://api.example.com/", "method", "TRACE")))
                .hasMessageContaining("payload.method");
    }

    @Test
    void missingUrlIsRejected() {
        assertThatThrownBy(() -> handler.validateTarget(Map.of()))
                .hasMessageContaining("payload.url is required");
    }
}
