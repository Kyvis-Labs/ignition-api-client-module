package com.kyvislabs.api.client.gateway.api.authentication;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tracks in-flight OAuth2 authorization-code attempts, keyed by a random, single-use {@code state}.
 *
 * The OAuth2 callback servlet is necessarily reachable without logging in to the gateway, so the
 * {@code state} it receives is the only thing tying a callback to an authorization the gateway
 * actually started. Previously state was just {@code "?name=<apiName>"}, which let anyone who could
 * reach the gateway overwrite an API's authorization code (wiping its working tokens), or inject an
 * authorization code for an account of their own choosing.
 *
 * This lives outside the {@link OAuth2} instance (and outside persisted config) on purpose: the API
 * instance is routinely replaced by a reload between starting an authorization and the callback
 * arriving, and the PKCE code verifier held here never needs to be persisted until the code that it
 * belongs to is actually received. Entries are lost on gateway restart, in which case the user just
 * starts the authorization again.
 */
public final class OAuth2PendingAuthorizations {
    private static final Duration TTL = Duration.ofMinutes(15);
    private static final SecureRandom RANDOM = new SecureRandom();

    public record Pending(String apiName, String codeVerifier, Instant expires) {
    }

    private static final Map<String, Pending> BY_STATE = new ConcurrentHashMap<>();
    // The most recent attempt per API, for flows where the user pastes the code back into the
    // gateway UI by hand instead of the provider redirecting to the callback servlet.
    private static final Map<String, String> LATEST_STATE_BY_API = new ConcurrentHashMap<>();

    private OAuth2PendingAuthorizations() {
    }

    /**
     * @param codeVerifier the PKCE code verifier for this attempt, or null when PKCE isn't used.
     * @return the new, unguessable state value to send in the authorization request.
     */
    public static String register(String apiName, String codeVerifier) {
        prune();
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String state = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        BY_STATE.put(state, new Pending(apiName, codeVerifier, Instant.now().plus(TTL)));
        LATEST_STATE_BY_API.put(apiName, state);
        return state;
    }

    /**
     * Removes and returns the attempt for {@code state}, if it exists and hasn't expired. Single-use:
     * a replayed callback with the same state is rejected.
     */
    public static Optional<Pending> consume(String state) {
        if (state == null) {
            return Optional.empty();
        }
        Pending pending = BY_STATE.remove(state);
        if (pending == null || pending.expires().isBefore(Instant.now())) {
            return Optional.empty();
        }
        LATEST_STATE_BY_API.remove(pending.apiName(), state);
        return Optional.of(pending);
    }

    /**
     * Removes and returns the most recent unexpired attempt for {@code apiName} - used when the user
     * pastes an authorization code into the gateway UI, where there is no state to match.
     */
    public static Optional<Pending> consumeLatest(String apiName) {
        String state = LATEST_STATE_BY_API.get(apiName);
        return state == null ? Optional.empty() : consume(state);
    }

    private static void prune() {
        Instant now = Instant.now();
        BY_STATE.entrySet().removeIf(e -> e.getValue().expires().isBefore(now));
        LATEST_STATE_BY_API.entrySet().removeIf(e -> !BY_STATE.containsKey(e.getValue()));
    }
}
