package com.kyvislabs.api.client.gateway.api.authentication;

import com.kyvislabs.api.client.common.exceptions.APIException;
import com.kyvislabs.api.client.gateway.api.API;
import com.kyvislabs.api.client.gateway.api.Headers;
import com.kyvislabs.api.client.gateway.api.ValueString;
import com.kyvislabs.api.client.gateway.api.functions.Function;
import com.kyvislabs.api.client.gateway.api.functions.Parameter;
import com.kyvislabs.api.client.gateway.api.interfaces.VariableStore;
import net.dongliu.requests.RawResponse;
import net.dongliu.requests.RequestBuilder;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.*;

public class TokenAuth extends AbstractAuthType {
    public static final String AUTH_TYPE = "token";
    public static final String VARIABLE_USER = "authType-token-username";
    public static final String VARIABLE_PASSWORD = "authType-token-password";
    public static final String VARIABLE_EXPIRATION = "authType-token-expiration";

    private Logger logger;
    private ValueString url;
    private ValueString usernameKey;
    private ValueString passwordKey;
    private Headers headers;
    private List<Parameter> parameters;
    private Integer expiresIn;
    private List<String> tokens;
    private long refreshMargin;
    // Set by invalidate() after a 401: the stored tokens were rejected, so ignore them until the next
    // successful authenticate(). Deliberately in-memory only - a reload starts from the persisted
    // tokens and recovers the same way on its first 401.
    private volatile boolean invalidated = false;
    // Only meaningful when no "tokens" are configured (the login's effect is then e.g. a cookie on a
    // shared session, with nothing persisted to check): whether this instance has logged in yet.
    private volatile boolean loggedIn = false;

    public TokenAuth(API api) {
        super(api);
        this.logger = LoggerFactory.getLogger(String.format("API.%s.TokenAuth", api.getName()));
        this.tokens = Collections.synchronizedList(new ArrayList<>());
        this.headers = new Headers(api);
    }

    @Override
    public void initializeVariables() {
        api.getVariables().setVariable(VARIABLE_USER, true, false, false);
        api.getVariables().setVariable(VARIABLE_PASSWORD, true, false, true);
        api.getVariables().setVariable(VARIABLE_EXPIRATION, false, true, false);
    }

    @Override
    public void parse(Integer version, Map yamlMap) throws APIException {
        if (!yamlMap.containsKey("url")) {
            throw new APIException("TokenAuth: Missing auth URL");
        }

        this.url = ValueString.parseValueString(api, yamlMap, "url", true);
        this.usernameKey = ValueString.parseValueString(api, yamlMap, "usernameKey", "username");
        this.passwordKey = ValueString.parseValueString(api, yamlMap, "passwordKey", "password");
        headers.parse(version, yamlMap);
        this.parameters = Parameter.parseParameters(api, version, yamlMap);
        this.expiresIn = yamlMap.get("expiresIn") == null ? null : Integer.valueOf(yamlMap.get("expiresIn").toString());
        this.refreshMargin = Long.parseLong(yamlMap.getOrDefault("refreshMargin", "60").toString());

        if (yamlMap.containsKey("tokens")) {
            List codesList = (List) yamlMap.get("tokens");
            for (Object codesObj : codesList) {
                Map codesMap = (Map) codesObj;
                tokens.add((String) codesMap.get("name"));
            }
        }
    }

    @Override
    public synchronized Map<String, Object> getHeadersMap() throws APIException {
        return new HashMap<>();
    }

    private boolean hasExpired() throws APIException {
        String expirationDateStr = api.getVariables().getVariable(VARIABLE_EXPIRATION);
        try {
            Instant expiration = TokenExpiry.parse(expirationDateStr);
            if (expiration == null) {
                return true;
            }
            boolean expired = TokenExpiry.isExpired(expiration, Math.min(refreshMargin, getExpiresIn() / 2));
            logger.debug("Expiration date: " + expirationDateStr + " (expired=" + expired + ")");
            return expired;
        } catch (Throwable ex) {
            throw new APIException("Token: Error checking expiration date", ex);
        }
    }

    private boolean hasAllTokens() {
        for (String token : getTokens()) {
            try {
                if (api.getVariables().getVariable("auth-" + token) == null) {
                    return false;
                }
            } catch (APIException ex) {
                // Not declared yet - never obtained.
                return false;
            }
        }
        return true;
    }

    @Override
    public synchronized boolean isAuthenticated() throws APIException {
        if (invalidated) {
            return false;
        }
        if (getTokens().isEmpty()) {
            if (!loggedIn) {
                return false;
            }
        } else if (!hasAllTokens()) {
            // Previously, with no expiresIn configured, this reported "authenticated" before any
            // login had ever happened, so the tokens were never fetched at all.
            return false;
        }
        return getExpiresIn() == null || !hasExpired();
    }

    @Override
    public boolean invalidate() {
        invalidated = true;
        return true;
    }

    private synchronized ValueString getUrl() {
        return url;
    }

    public synchronized ValueString getUsernameKey() {
        return usernameKey;
    }

    public synchronized ValueString getPasswordKey() {
        return passwordKey;
    }

    public synchronized Headers getHeaders() {
        return headers;
    }

    public synchronized List<Parameter> getParameters() {
        return parameters;
    }

    public synchronized Integer getExpiresIn() {
        return expiresIn;
    }

    public synchronized List<String> getTokens() {
        return tokens;
    }

    @Override
    public void authenticate(VariableStore store) throws APIException {
        String url = getUrl().getValue(store);

        Map<String, Object> headersMap = getHeaders().getHeadersMap(store);
        headersMap.put("Content-Type", "application/json");

        JSONObject bodyObj = new JSONObject();

        try {
            bodyObj.put(getUsernameKey().getValue(store), api.getVariables().getVariable(VARIABLE_USER));
            bodyObj.put(getPasswordKey().getValue(store), api.getVariables().getVariable(VARIABLE_PASSWORD));
            for (net.dongliu.requests.Parameter parameter : Parameter.getParameters(getParameters(), store)) {
                bodyObj.put(parameter.name(), parameter.value());
            }
        } catch (Throwable ex) {
            throw new APIException("Error getting body", ex);
        }

        String body = bodyObj.toString();

        RequestBuilder builder = api.getRequestBuilder(url, Function.Method.POST).headers(headersMap).body(body);
        if (logger.isDebugEnabled()) {
            logger.debug(api.getName() + " request [method=" + Function.Method.POST.toString() + ", url=" + url
                    + ", headers=" + Redact.map(headersMap) + ", params=none, body=<redacted login body>]");
        }

        RawResponse res = builder.send();
        boolean success = res.statusCode() >= 200 && res.statusCode() <= 299;

        if (success) {
            try {
                String response = res.readToText();
                JSONObject responseObj = new JSONObject(response);

                // Batched into one persist/reload (see Variables.batchUpdate()). This also fixes a
                // latent bug: these dynamically-named "auth-" tokens use the 5-arg setVariable()
                // overload (needed to set hidden/sensitive metadata, since they're new variables not
                // declared by initializeVariables()), which never persists on its own by design -
                // previously they only got flushed to disk as an incidental side effect of the
                // expiration setVariable() call below, so if expiresIn wasn't configured they never
                // persisted at all and were silently lost on every gateway restart. batchUpdate()
                // always persists once at the end regardless of which calls ran inside it.
                api.getVariables().batchUpdate(() -> {
                    try {
                        for (String token : getTokens()) {
                            String tokenValue = responseObj.getString(token);
                            api.getVariables().setVariable("auth-" + token, false, true, true, tokenValue);
                        }

                        if (getExpiresIn() != null) {
                            api.getVariables().setVariable(VARIABLE_EXPIRATION, TokenExpiry.fromNow(getExpiresIn()));
                        }
                    } catch (Exception ex) {
                        // Runnable.run() can't declare checked exceptions; rethrow unchecked so the
                        // outer catch(Throwable) below still handles it (JSONException is checked here).
                        throw new RuntimeException(ex);
                    }
                });
                invalidated = false;
                loggedIn = true;
            } catch (Throwable ex) {
                // Previously only logged (without the exception), leaving the caller to carry on as
                // if the login had worked.
                throw new APIException("Token: Error parsing login response", ex);
            }
        } else {
            logger.debug("Failed authentication (" + res.statusCode() + ")");
            throw new APIException("Token: Failed login (HTTP " + res.statusCode() + ")");
        }
    }
}
