package com.kyvislabs.api.client.gateway.api;

import com.kyvislabs.api.client.common.exceptions.APIException;
import com.kyvislabs.api.client.gateway.api.authentication.AbstractAuthType;
import com.kyvislabs.api.client.gateway.api.authentication.AuthTypeInterface;
import com.kyvislabs.api.client.gateway.api.interfaces.VariableStore;
import com.kyvislabs.api.client.gateway.api.interfaces.YamlParser;

import java.util.Map;

public class AuthType implements YamlParser, AuthTypeInterface {
    private API api;
    private AbstractAuthType authType;
    // Guards authenticate()/reauthenticate() below. FunctionExecutor calls these from independent
    // scheduled threads (one per function). Two functions detecting "not authenticated" at once must
    // not both run a token/code exchange: for an authorization-code grant the code is single-use, so
    // the loser's exchange fails and its failure handling could wipe out the winner's new token.
    private final Object authLock = new Object();
    // Incremented after every successful authentication. A caller records the generation before
    // sending a request; if that request is rejected with 401, reauthenticate() compares it to the
    // current generation to tell "my credentials were rejected" (same generation - invalidate and log
    // in again) apart from "someone already logged in again since I sent it" (newer generation - just
    // retry with the new credentials). Comparing generations rather than calling isAuthenticated()
    // matters: after a 401, isAuthenticated() can still say true (a revoked token that hasn't reached
    // its local expiry, a timed-out server session), which used to make the 401 recovery a no-op.
    private long generation = 0;

    public AuthType(API api) {
        this.api = api;
    }

    public void parse(Integer version, Map yamlMap) throws APIException {
        this.authType = AbstractAuthType.getAuthType(api, version, yamlMap);
    }

    @Override
    public void initializeVariables() throws APIException {
        authType.initializeVariables();
    }

    public synchronized AbstractAuthType getAuthType() {
        return authType;
    }

    @Override
    public synchronized Map<String, Object> getHeadersMap() throws APIException {
        return authType.getHeadersMap();
    }

    @Override
    public synchronized boolean requiresSession() {
        return authType.requiresSession();
    }

    @Override
    public synchronized boolean isAuthenticated() throws APIException {
        return authType.isAuthenticated();
    }

    @Override
    public synchronized boolean isAuthorized() throws APIException {
        return authType.isAuthorized();
    }

    /**
     * @return the current authentication generation - record this before sending a request and pass
     * it to {@link #reauthenticate(VariableStore, long)} if the request comes back 401.
     */
    public long getGeneration() {
        synchronized (authLock) {
            return generation;
        }
    }

    /**
     * Authenticates if (and only if) not already authenticated. Safe to call concurrently: callers
     * that were waiting on the lock while another thread authenticated return without a second
     * exchange.
     */
    @Override
    public void authenticate(VariableStore store) throws APIException {
        synchronized (authLock) {
            if (authType.isAuthenticated()) {
                return;
            }
            authType.authenticate(store);
            generation++;
        }
    }

    /**
     * Recovers from a 401 for a request that was sent using credentials of generation
     * {@code generationUsed}.
     *
     * @return true if the request should be retried.
     */
    public boolean reauthenticate(VariableStore store, long generationUsed) throws APIException {
        synchronized (authLock) {
            if (generation != generationUsed) {
                // Someone else already re-authenticated after this request was sent - retry with
                // the new credentials instead of throwing them away again.
                return true;
            }
            if (!authType.invalidate()) {
                return false;
            }
            authType.authenticate(store);
            generation++;
            return true;
        }
    }
}
