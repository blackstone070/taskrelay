package com.taskrelay.handler;

import java.util.Map;

/**
 * What a handler gets for one attempt. The idempotency key is the same on every attempt of the
 * same run (rule 7), so a receiver can recognise a repeated delivery.
 */
public record JobContext(
        long runId,
        long jobId,
        int attempt,
        String idempotencyKey,
        Map<String, Object> payload
) {

    public String requiredString(String key) {
        Object value = payload.get(key);
        if (!(value instanceof String s) || s.isBlank()) {
            throw new IllegalArgumentException("payload." + key + " must be a non-empty string");
        }
        return s;
    }

    public String optionalString(String key, String fallback) {
        Object value = payload.get(key);
        return value instanceof String s && !s.isBlank() ? s : fallback;
    }

    public long optionalLong(String key, long fallback) {
        Object value = payload.get(key);
        return value instanceof Number n ? n.longValue() : fallback;
    }
}
