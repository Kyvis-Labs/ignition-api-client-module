package com.kyvislabs.api.client.gateway.api.authentication;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

/**
 * Shared token-expiration handling for OAuth2/TokenAuth.
 *
 * New values are written as ISO-8601 instants (e.g. "2026-11-30T18:04:05Z"), which are unambiguous
 * across DST transitions and gateway timezone changes. Values persisted by older versions of this
 * module used a zone-less "yyyy-MM-dd HH:mm:ss" local time; those are still read (interpreted in the
 * gateway's default zone) so upgrading doesn't force every API to re-authenticate.
 */
public final class TokenExpiry {
    private static final DateTimeFormatter LEGACY_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private TokenExpiry() {
    }

    public static String fromNow(long seconds) {
        return Instant.now().plusSeconds(seconds).toString();
    }

    /**
     * @return the parsed expiration, or null if the value is blank (never set).
     * @throws DateTimeParseException if the value is in neither the current nor the legacy format.
     */
    public static Instant parse(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException ex) {
            return LocalDateTime.parse(value, LEGACY_FORMATTER).atZone(ZoneId.systemDefault()).toInstant();
        }
    }

    /**
     * A token is treated as expired {@code marginSeconds} before its real expiration, so a request
     * isn't sent with a token that expires while the request is in flight.
     */
    public static boolean isExpired(Instant expiration, long marginSeconds) {
        return !expiration.minusSeconds(marginSeconds).isAfter(Instant.now());
    }
}
