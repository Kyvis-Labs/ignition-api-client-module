package com.kyvislabs.api.client.gateway.api.functions;

import java.nio.charset.StandardCharsets;

/**
 * The outcome of one function execution, as returned by system.api.getLastResult() /
 * system.api.invokeFunctionSync().
 *
 * @param statusCode  HTTP status, or null if no response was received (e.g. a network error)
 * @param contentType response Content-Type, if any
 * @param body        response body after the function's responseFormat (base64 for responseType: bytes);
 *                    null if truncated away
 * @param timestamp   when the execution finished, epoch ms
 * @param durationMs  total execution time
 * @param success     2xx (or an allowedErrorCodes status) and no exception
 * @param error       exception message if the execution failed without a usable response
 * @param truncated   true if body exceeded cacheMaxBytes and was dropped
 */
public record LastResult(Integer statusCode, String contentType, String body, long timestamp, long durationMs,
                         boolean success, String error, boolean truncated) {
    public static final int DEFAULT_MAX_BYTES = 1024 * 1024;

    LastResult truncatedTo(int maxBytes) {
        if (body == null || maxBytes <= 0 || body.length() <= maxBytes / 4) {
            return this;
        }
        if (body.getBytes(StandardCharsets.UTF_8).length <= maxBytes) {
            return this;
        }
        return new LastResult(statusCode, contentType, null, timestamp, durationMs, success, error, true);
    }
}
