package com.kyvislabs.api.client.gateway.api.authentication;

import com.kyvislabs.api.client.common.exceptions.APIException;
import com.kyvislabs.api.client.gateway.api.interfaces.VariableStore;

import java.util.Map;

public interface AuthTypeInterface {
    public abstract void initializeVariables() throws APIException;

    public abstract Map<String, Object> getHeadersMap() throws APIException;

    public abstract boolean requiresSession();

    public abstract boolean isAuthorized() throws APIException;

    public abstract boolean isAuthenticated() throws APIException;

    public abstract void authenticate(VariableStore store) throws APIException;

    /**
     * Called after the remote API rejected a request with 401, to discard whatever credentials made
     * that request so the next authenticate() really obtains new ones (rather than isAuthenticated()
     * reporting the rejected credentials as still valid, e.g. a revoked token whose local expiry
     * hasn't passed, or a server-side session that has timed out).
     *
     * @return true if re-authenticating could produce different credentials and the request is worth
     * retrying; false for static credentials (basic auth, a fixed bearer token, no auth) where a
     * retry would just be rejected again.
     */
    default boolean invalidate() throws APIException {
        return false;
    }
}
