package com.taskrelay.security;

import com.taskrelay.error.ApiError;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.List;

/**
 * Every /api/** request must send header "X-API-Key" with the configured key; otherwise 401.
 * Health, metrics and Swagger stay open so Docker/Prometheus can reach them.
 *
 * A servlet filter rather than Spring Security: one shared key needs ~40 lines, and every line is explainable.
 */
@Component
public class ApiKeyFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-API-Key";

    private final byte[] expectedKey;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public ApiKeyFilter(@Value("${taskrelay.security.api-key:}") String apiKey, ObjectMapper objectMapper, Clock clock) {
        // Fail fast: starting without a key would silently leave the API open.
        if (apiKey == null || apiKey.length() < 16) {
            throw new IllegalStateException(
                    "taskrelay.security.api-key (env TASKRELAY_API_KEY) must be set to at least 16 characters");
        }
        this.expectedKey = apiKey.getBytes(StandardCharsets.UTF_8);
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String given = request.getHeader(HEADER);
        // MessageDigest.isEqual compares in constant time, so response timing doesn't leak how much of the key matched.
        if (given != null && MessageDigest.isEqual(given.getBytes(StandardCharsets.UTF_8), expectedKey)) {
            chain.doFilter(request, response);
            return;
        }
        ApiError body = new ApiError(clock.instant(), 401, HttpStatus.UNAUTHORIZED.getReasonPhrase(),
                "Missing or invalid " + HEADER + " header", request.getRequestURI(), List.of());
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(objectMapper.writeValueAsString(body));
    }
}
