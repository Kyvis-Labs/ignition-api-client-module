package com.kyvislabs.api.client.gateway.records;

import com.inductiveautomation.ignition.gateway.dataroutes.openapi.annotations.Description;

import java.util.List;

/**
 * Runtime authentication state for one API (OAuth2 access/refresh tokens, expiry, authorization code,
 * PKCE verifier, TokenAuth tokens...), stored as its own ConfigurationManager resource with the same
 * name as the API's {@link APIResource}.
 *
 * Kept separate from APIResource so that a token refresh doesn't modify the API's configuration -
 * every APIResource change reloads the whole API, which a refresh every hour or so has no business
 * doing. It still lives in the "core" resource collection, so it syncs to a redundant backup gateway
 * exactly like the API configuration itself (a rotated refresh token must be on the backup when it
 * takes over).
 *
 * Which variables belong here is decided by their metadata: hidden and not required, i.e. state the
 * auth flows maintain themselves rather than anything a user enters (see Variables.isRuntimeState).
 */
public record APICredentials(
        @Description("Runtime authentication state (tokens, expirations, authorization codes)")
        List<APIResource.APIVariable> variables
) {
}
