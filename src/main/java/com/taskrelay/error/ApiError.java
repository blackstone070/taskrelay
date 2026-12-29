package com.taskrelay.error;

import java.time.Instant;
import java.util.List;

/**
 * The one error format every endpoint returns, so clients handle errors the same way everywhere.
 * fieldErrors is empty unless the problem is invalid input.
 */
public record ApiError(
        Instant timestamp,
        int status,
        String error,
        String message,
        String path,
        List<FieldError> fieldErrors
) {

    public record FieldError(String field, String message) {
    }
}
