package com.kyvislabs.api.client.gateway.api.authentication;

import java.util.Collection;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Masks credential-looking values before they reach debug logs. Debug logging is commonly turned on
 * in the field to diagnose an API, and log files are routinely attached to support tickets - they
 * shouldn't carry passwords, client secrets, or bearer/refresh tokens.
 */
public final class Redact {
    private static final String MASK = "****";
    private static final Pattern SENSITIVE_NAME = Pattern.compile(
            "(?i).*(authorization|secret|password|passwd|token|cookie|api[-_]?key|code|verifier|assertion|captcha|2fa).*");

    private Redact() {
    }

    public static boolean isSensitive(String name) {
        return name != null && SENSITIVE_NAME.matcher(name).matches();
    }

    public static String value(String name, Object value) {
        if (value == null) {
            return "null";
        }
        return isSensitive(name) ? MASK : value.toString();
    }

    public static String map(Map<String, ?> map) {
        if (map == null) {
            return "{}";
        }
        return map.entrySet().stream()
                .map(e -> e.getKey() + "=" + value(e.getKey(), e.getValue()))
                .collect(Collectors.joining(", ", "{", "}"));
    }

    public static String entries(Collection<? extends Map.Entry<String, ?>> entries) {
        if (entries == null) {
            return "{}";
        }
        return entries.stream()
                .map(e -> e.getKey() + "=" + value(e.getKey(), e.getValue()))
                .collect(Collectors.joining(", ", "{", "}"));
    }
}
