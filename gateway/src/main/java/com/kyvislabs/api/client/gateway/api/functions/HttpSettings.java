package com.kyvislabs.api.client.gateway.api.functions;

import com.kyvislabs.api.client.common.exceptions.APIException;
import net.dongliu.requests.RequestBuilder;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * HTTP timeouts and transient-failure retry, configurable at the API level (top-level
 * {@code timeouts:} / {@code httpRetry:}) and overridable per function.
 *
 * <pre>
 * timeouts:
 *   connect: 5000     # ms to establish the connection (default 3000)
 *   read: 30000       # ms to wait for data once connected (default 5000)
 * httpRetry:
 *   max: 3                           # retries after the first attempt (default 3)
 *   statusCodes: [429, 502, 503, 504] # default
 *   networkErrors: true              # also retry connection failures/timeouts (default true)
 *   backoff: 1000                    # first delay in ms, doubled each retry (default 1000)
 *   maxBackoff: 30000                # cap on any single delay, incl. Retry-After (default 30000)
 * </pre>
 */
public final class HttpSettings {
    public record Timeouts(Integer connectMs, Integer readMs) {
        public void apply(RequestBuilder builder) {
            if (connectMs != null) {
                builder.connectTimeout(connectMs);
            }
            if (readMs != null) {
                builder.socksTimeout(readMs);
            }
        }
    }

    public record Retry(int max, Set<Integer> statusCodes, boolean networkErrors, long backoffMs, long maxBackoffMs) {
        public boolean retriesStatus(int statusCode) {
            return statusCodes.contains(statusCode);
        }

        /**
         * Delay before retry number {@code attempt} (1-based): exponential with jitter, or the server's
         * Retry-After when it sent one, never more than maxBackoff.
         */
        public long delayMs(int attempt, String retryAfterHeader) {
            Long retryAfter = parseRetryAfterMs(retryAfterHeader);
            if (retryAfter != null) {
                return Math.min(Math.max(retryAfter, 0), maxBackoffMs);
            }
            long exp = backoffMs * (1L << Math.min(attempt - 1, 20));
            long jitter = ThreadLocalRandom.current().nextLong(Math.max(1, exp / 4));
            return Math.min(exp + jitter, maxBackoffMs);
        }
    }

    private HttpSettings() {
    }

    public static Timeouts parseTimeouts(Map yamlMap) throws APIException {
        Object obj = yamlMap.get("timeouts");
        if (obj == null) {
            return null;
        }
        if (!(obj instanceof Map<?, ?> map)) {
            throw new APIException("timeouts must be a map with connect/read in milliseconds");
        }
        return new Timeouts(intOrNull(map.get("connect")), intOrNull(map.get("read")));
    }

    public static Retry parseRetry(Map yamlMap) throws APIException {
        Object obj = yamlMap.get("httpRetry");
        if (obj == null) {
            return null;
        }
        if (!(obj instanceof Map<?, ?> map)) {
            throw new APIException("httpRetry must be a map");
        }
        Set<Integer> codes = Set.of(429, 502, 503, 504);
        if (map.get("statusCodes") instanceof List<?> list) {
            List<Integer> parsed = new ArrayList<>();
            for (Object o : list) {
                parsed.add(Integer.valueOf(o.toString()));
            }
            codes = Set.copyOf(parsed);
        }
        Integer max = intOrNull(map.get("max"));
        Integer backoff = intOrNull(map.get("backoff"));
        Integer maxBackoff = intOrNull(map.get("maxBackoff"));
        Object networkErrors = map.get("networkErrors");
        return new Retry(
                max == null ? 3 : Math.max(0, max),
                codes,
                networkErrors == null || Boolean.parseBoolean(networkErrors.toString()),
                backoff == null ? 1000 : Math.max(0, backoff),
                maxBackoff == null ? 30000 : Math.max(0, maxBackoff));
    }

    private static Integer intOrNull(Object value) {
        return value == null ? null : Integer.valueOf(value.toString());
    }

    static Long parseRetryAfterMs(String header) {
        if (header == null || header.isBlank()) {
            return null;
        }
        String value = header.trim();
        try {
            return Long.parseLong(value) * 1000L;
        } catch (NumberFormatException ignored) {
            // Not delta-seconds - try an HTTP-date.
        }
        try {
            ZonedDateTime when = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME);
            return Duration.between(ZonedDateTime.now(when.getZone()), when).toMillis();
        } catch (Exception ignored) {
            return null;
        }
    }
}
