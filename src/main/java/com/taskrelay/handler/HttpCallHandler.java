package com.taskrelay.handler;

import com.taskrelay.job.JobType;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * HTTP_CALL: calls payload.url with payload.method (default GET) and optional payload.body.
 *
 * Safety rules, because the URL comes from a user:
 *  - only http/https, and only hosts in taskrelay.http.allowed-hosts (otherwise anyone could make
 *    our servers call internal addresses: "server-side request forgery");
 *  - redirects are NOT followed, so an allowed host can't bounce us to a forbidden one;
 *  - connect and request timeouts, so a slow server can't hold a worker thread forever.
 * Every request carries an Idempotency-Key header (rule 7).
 */
@Component
public class HttpCallHandler implements JobHandler {

    private static final Set<String> METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE");

    private final HttpCallProperties properties;
    /** Created on first use: API-only code paths (URL validation) never need a network client. */
    private volatile HttpClient client;

    public HttpCallHandler(HttpCallProperties properties) {
        this.properties = properties;
    }

    /** Double-checked locking: at most one client is built even if several pool threads call this at once. */
    private HttpClient client() {
        HttpClient c = client;
        if (c == null) {
            synchronized (this) {
                c = client;
                if (c == null) {
                    c = HttpClient.newBuilder()
                            .connectTimeout(properties.connectTimeout())
                            .followRedirects(HttpClient.Redirect.NEVER)
                            .build();
                    client = c;
                }
            }
        }
        return c;
    }

    @Override
    public JobType type() {
        return JobType.HTTP_CALL;
    }

    @Override
    public void execute(JobContext context) throws Exception {
        URI uri = validateTarget(context.payload());
        String method = context.optionalString("method", "GET").toUpperCase(Locale.ROOT);
        String body = context.optionalString("body", null);

        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(properties.requestTimeout())
                .header("Idempotency-Key", context.idempotencyKey())
                .header("Content-Type", "application/json")
                .method(method, body == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body))
                .build();

        HttpResponse<Void> response = client().send(request, HttpResponse.BodyHandlers.discarding());
        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            throw new IllegalStateException("HTTP " + method + " " + uri + " returned " + status);
        }
    }

    /**
     * Also called when the job is created, so a bad URL is rejected with 400 straight away
     * instead of failing later in a worker.
     */
    public URI validateTarget(Map<String, Object> payload) {
        Object raw = payload.get("url");
        if (!(raw instanceof String url) || url.isBlank()) {
            throw new IllegalArgumentException("payload.url is required for HTTP_CALL");
        }
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("payload.url is not a valid URL");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new IllegalArgumentException("payload.url must use http or https");
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        boolean allowed = properties.allowedHosts().stream()
                .anyMatch(h -> h.toLowerCase(Locale.ROOT).equals(host));
        if (!allowed) {
            throw new IllegalArgumentException("Host '" + host + "' is not in taskrelay.http.allowed-hosts");
        }
        Object method = payload.getOrDefault("method", "GET");
        if (!(method instanceof String m) || !METHODS.contains(m.toUpperCase(Locale.ROOT))) {
            throw new IllegalArgumentException("payload.method must be one of " + METHODS);
        }
        return uri;
    }
}
