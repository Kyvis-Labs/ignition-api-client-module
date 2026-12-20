package com.kyvislabs.api.client.gateway.api.authentication;

import com.inductiveautomation.ignition.common.gateway.HttpURL;
import com.kyvislabs.api.client.common.exceptions.APIException;
import com.kyvislabs.api.client.gateway.api.API;
import com.kyvislabs.api.client.gateway.api.Headers;
import com.kyvislabs.api.client.gateway.api.ValueString;
import com.kyvislabs.api.client.gateway.api.functions.Function;
import com.kyvislabs.api.client.gateway.api.interfaces.VariableStore;
import com.kyvislabs.api.client.gateway.managers.CertificateManager;
import net.dongliu.requests.*;
import net.dongliu.requests.utils.URLUtils;
import org.apache.commons.codec.binary.Base64;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

public class OAuth2 extends AbstractAuthType {
    public static final String AUTH_TYPE = "oauth2";
    public static final String VARIABLE_CLIENT_ID = "authType-oauth2-client-id";
    public static final String VARIABLE_CLIENT_SECRET = "authType-oauth2-client-secret";
    public static final String VARIABLE_USERNAME = "authType-oauth2-username";
    public static final String VARIABLE_PASSWORD = "authType-oauth2-password";
    public static final String VARIABLE_AUTHORIZATION_CODE = "authType-oauth2-auth-code";
    public static final String VARIABLE_ACCESS_TOKEN = "authType-oauth2-access-token";
    public static final String VARIABLE_TOKEN_TYPE = "authType-oauth2-token-type";
    public static final String VARIABLE_EXPIRATION = "authType-oauth2-expiration";
    public static final String VARIABLE_REFRESH_TOKEN = "authType-oauth2-refresh-token";
    public static final String VARIABLE_2FA_CODE = "authType-oauth2-2fa-code";
    public static final String VARIABLE_2FA_CODE_WAITING = "authType-oauth2-2fa-code-waiting";
    public static final String VARIABLE_BEARER_CLIENT_ID = "authType-oauth2-bearer-client-id";
    public static final String VARIABLE_BEARER_CLIENT_SECRET = "authType-oauth2-bearer-client-secret";
    public static final String VARIABLE_BEARER_ACCESS_TOKEN = "authType-oauth2-bearer-access-token";
    public static final String VARIABLE_PKCE_CODE_VERIFIER = "authType-oauth2-pkce-code-verifier";
    public static final String VARIABLE_PKCE_CODE_CHALLENGE = "authType-oauth2-pkce-code-challenge";

    // OAuth2 error codes (RFC 6749 section 5.2) that mean the request can never succeed as-is: the
    // grant (code/refresh token) is dead or the client credentials/config are wrong. Anything else -
    // 5xx, 429, network errors, "temporarily_unavailable" - is treated as transient: the stored
    // tokens are kept and the next execution simply tries again.
    private static final Set<String> TRANSIENT_ERRORS = Set.of("temporarily_unavailable", "server_error", "slow_down");

    private Logger logger;
    private ValueString authUrl;
    private ValueString accessTokenUrl;
    private String accessTokenKey;
    private String usernameInput, passwordInput;
    private ValueString bearerAccessTokenUrl;
    private ValueString redirectUrl;
    private ValueString captchaUrl;
    private Headers headers;
    private String scope;
    private GrantType grantType;
    private ValueString clientId;
    private ValueString clientSecret;
    private ValueString bearerClientId;
    private ValueString bearerClientSecret;
    private String bearerGrantType;
    private boolean twoFactor;
    private boolean captcha;
    private boolean pkce, authCode;
    private boolean randomUserAgent;
    private String userAgent = null;
    private long refreshMargin;
    // How the client ID and secret reach the token endpoint: an HTTP Basic header (RFC 6749 2.3.1,
    // "client_secret_basic") or form fields in the body ("client_secret_post").
    private boolean basicClientAuth;
    private int defaultExpiresIn;
    private Map<String, String> authParameters;
    // Set by invalidate() after the API rejected our access token with a 401 - forces the next
    // authenticate() to obtain a new token even though the stored one hasn't reached its expiry.
    private volatile boolean invalidated = false;
    // Lifetime of the most recently obtained token, if known in this instance - caps the refresh
    // margin so a provider issuing very short-lived tokens isn't treated as permanently expired.
    private volatile long lastLifetimeSeconds = -1;

    private Session session;
    private Map<String, Object> authBody;
    private List<Map.Entry<String, String>> authParams;
    private String authRedirectUrl;
    private String pendingState;

    public OAuth2(API api) {
        super(api);
        this.logger = LoggerFactory.getLogger(String.format("API.%s.OAuth2", api.getName()));
        this.headers = new Headers(api);
    }

    @Override
    public void parse(Integer version, Map yamlMap) throws APIException {
        this.grantType = GrantType.valueOf(yamlMap.getOrDefault("grantType", "AUTHORIZATIONCODE").toString().toUpperCase());

        if (this.grantType.equals(GrantType.AUTHORIZATIONCODE) && !yamlMap.containsKey("authUrl")) {
            throw new APIException("OAuth2: Missing auth URL");
        }

        if (!yamlMap.containsKey("accessTokenUrl")) {
            throw new APIException("OAuth2: Missing access token URL");
        }

        if (!grantType.equals(GrantType.CLIENTCREDENTIALS) && !yamlMap.containsKey("scope")) {
            throw new APIException("OAuth2: Missing scope");
        }

        this.authUrl = ValueString.parseValueString(api, yamlMap, "authUrl", this.grantType.equals(GrantType.AUTHORIZATIONCODE));
        headers.parse(version, yamlMap);
        this.accessTokenUrl = ValueString.parseValueString(api, yamlMap, "accessTokenUrl", true);
        this.accessTokenKey = (String) yamlMap.getOrDefault("accessTokenKey", "access_token");
        this.usernameInput = (String) yamlMap.getOrDefault("usernameInput", "username");
        this.passwordInput = (String) yamlMap.getOrDefault("passwordInput", "password");
        this.bearerAccessTokenUrl = ValueString.parseValueString(api, yamlMap, "bearerAccessTokenUrl", false);
        this.redirectUrl = ValueString.parseValueString(api, yamlMap, "redirectUrl", false);
        this.captchaUrl = ValueString.parseValueString(api, yamlMap, "captchaUrl", false);
        this.scope = (String) yamlMap.get("scope");

        this.clientId = ValueString.parseValueString(api, yamlMap, "clientId");
        this.clientSecret = ValueString.parseValueString(api, yamlMap, "clientSecret");
        this.bearerClientId = ValueString.parseValueString(api, yamlMap, "bearerClientId");
        this.bearerClientSecret = ValueString.parseValueString(api, yamlMap, "bearerClientSecret");
        this.bearerGrantType = (String) yamlMap.getOrDefault("bearerGrantType", null);

        // The README has always documented "twoFactor" while the code only read "2fa" - accept both.
        this.twoFactor = Boolean.valueOf(yamlMap.getOrDefault("twoFactor", yamlMap.getOrDefault("2fa", "false")).toString());
        this.captcha = Boolean.valueOf(yamlMap.getOrDefault("captcha", "false").toString());
        this.pkce = Boolean.valueOf(yamlMap.getOrDefault("pkce", "false").toString());
        this.authCode = Boolean.valueOf(yamlMap.getOrDefault("authCode", "false").toString());
        this.randomUserAgent = Boolean.valueOf(yamlMap.getOrDefault("randomUserAgent", "false").toString());
        this.refreshMargin = Long.parseLong(yamlMap.getOrDefault("refreshMargin", "60").toString());
        // Defaults keep what every previous version did: Basic for client credentials, the body otherwise.
        String clientAuth = yamlMap.getOrDefault("clientAuth",
                this.grantType.equals(GrantType.CLIENTCREDENTIALS) ? "basic" : "body").toString().trim().toLowerCase();
        if (!clientAuth.equals("basic") && !clientAuth.equals("body")) {
            throw new APIException("OAuth2: clientAuth must be basic or body");
        }
        this.basicClientAuth = clientAuth.equals("basic");
        this.defaultExpiresIn = Integer.parseInt(yamlMap.getOrDefault("defaultExpiresIn", "3600").toString());

        // Extra query parameters for the authorization URL. Defaults to Google's access_type/prompt
        // pair, which every previous version sent unconditionally (and which Google needs in order to
        // issue a refresh token); configuring authParameters replaces them.
        this.authParameters = new LinkedHashMap<>();
        if (yamlMap.get("authParameters") instanceof Map<?, ?> paramsMap) {
            paramsMap.forEach((k, v) -> authParameters.put(String.valueOf(k), String.valueOf(v)));
        } else {
            authParameters.put("access_type", "offline");
            authParameters.put("prompt", "consent");
        }
    }

    @Override
    public void initializeVariables() {
        if (getClientId() == null) {
            api.getVariables().setVariable(VARIABLE_CLIENT_ID, true, false, false);
        }

        if (getGrantType().equals(GrantType.PASSWORD) || requiresPKCE()) {
            api.getVariables().setVariable(VARIABLE_USERNAME, true, false, false);
            api.getVariables().setVariable(VARIABLE_PASSWORD, true, false, true);
        }

        if (!getGrantType().equals(GrantType.PASSWORD) && !requiresPKCE()) {
            if (getClientSecret() == null) {
                api.getVariables().setVariable(VARIABLE_CLIENT_SECRET, true, false, true);
            }
        }

        if (getGrantType().equals(GrantType.AUTHORIZATIONCODE)) {
            api.getVariables().setVariable(VARIABLE_AUTHORIZATION_CODE, false, true, true);

            if (requiresPKCE()) {
                api.getVariables().setVariable(VARIABLE_PKCE_CODE_VERIFIER, false, true, true);
                api.getVariables().setVariable(VARIABLE_PKCE_CODE_CHALLENGE, false, true, true);
            }

            if (requiresBearerAccessToken()) {
                if (getBearerClientId() == null) {
                    api.getVariables().setVariable(VARIABLE_BEARER_CLIENT_ID, true, false, false);
                }
                if (getBearerClientSecret() == null) {
                    api.getVariables().setVariable(VARIABLE_BEARER_CLIENT_SECRET, true, false, true);
                }
                api.getVariables().setVariable(VARIABLE_BEARER_ACCESS_TOKEN, false, true, true);
            }
        }

        if (requiresTwoFactor()) {
            api.getVariables().setVariable(VARIABLE_2FA_CODE, false, true, true);
            api.getVariables().setVariable(VARIABLE_2FA_CODE_WAITING, false, true, false);
        }

        api.getVariables().setVariable(VARIABLE_ACCESS_TOKEN, false, true, true);
        api.getVariables().setVariable(VARIABLE_TOKEN_TYPE, false, true, false);
        api.getVariables().setVariable(VARIABLE_EXPIRATION, false, true, false);
        api.getVariables().setVariable(VARIABLE_REFRESH_TOKEN, false, true, true);
    }

    public synchronized ValueString getAuthUrl() {
        return authUrl;
    }

    public synchronized ValueString getAccessTokenUrl() {
        return accessTokenUrl;
    }

    public synchronized String getAccessTokenKey() {
        return accessTokenKey;
    }

    public synchronized String getUsernameInput() {
        return usernameInput;
    }

    public synchronized String getPasswordInput() {
        return passwordInput;
    }

    public synchronized ValueString getRedirectUrl() {
        return redirectUrl;
    }

    public synchronized ValueString getCaptchaUrl() {
        return captchaUrl;
    }

    public synchronized ValueString getBearerAccessTokenUrl() {
        return bearerAccessTokenUrl;
    }

    public synchronized boolean requiresBearerAccessToken() {
        return getBearerAccessTokenUrl() != null;
    }

    public synchronized String getScope() {
        return scope;
    }

    public synchronized GrantType getGrantType() {
        return grantType;
    }

    public synchronized ValueString getClientId() {
        return clientId;
    }

    public String getActualClientId() throws APIException {
        if (getClientId() != null) {
            return getClientId().getValue();
        }
        return api.getVariables().getVariable(VARIABLE_CLIENT_ID);
    }

    public synchronized ValueString getClientSecret() {
        return clientSecret;
    }

    public String getActualClientSecret() throws APIException {
        if (getClientSecret() != null) {
            return getClientSecret().getValue();
        }

        try {
            return api.getVariables().getVariable(VARIABLE_CLIENT_SECRET);
        } catch (Throwable t) {

        }

        return null;
    }

    public synchronized ValueString getBearerClientId() {
        return bearerClientId;
    }

    public String getActualBearerClientId() throws APIException {
        if (getBearerClientId() != null) {
            return getBearerClientId().getValue();
        }
        return api.getVariables().getVariable(VARIABLE_BEARER_CLIENT_ID);
    }

    public synchronized ValueString getBearerClientSecret() {
        return bearerClientSecret;
    }

    public String getActualBearerClientSecret() throws APIException {
        if (getBearerClientSecret() != null) {
            return getBearerClientSecret().getValue();
        }
        return api.getVariables().getVariable(VARIABLE_BEARER_CLIENT_SECRET);
    }

    public synchronized String getBearerGrantType() {
        return bearerGrantType;
    }

    public synchronized boolean requiresTwoFactor() {
        return twoFactor;
    }

    public synchronized boolean requiresCaptcha() {
        return captcha;
    }

    public synchronized boolean isRandomUserAgent() {
        return randomUserAgent;
    }

    public synchronized boolean requiresPKCE() {
        return pkce;
    }

    public synchronized boolean requiresAuthCode() {
        return authCode;
    }

    public synchronized String getCodeVerifier() throws APIException {
        return api.getVariables().getVariable(VARIABLE_PKCE_CODE_VERIFIER);
    }

    public synchronized Headers getHeaders() {
        return headers;
    }

    /**
     * Starts a new authorization attempt and returns the URL the user should open. Each call
     * registers a fresh single-use state (and, for PKCE, a fresh code verifier) - this is a mutating
     * operation and must only be invoked when the user actually starts an authorization, not merely
     * to display status.
     */
    public String startAuthorization() throws Exception {
        String url = getAuthUrl().getValue();

        if (requiresPKCE() && !requiresAuthCode()) {
            // Scraping flow - the gateway itself drives the login page via getAuthorizationPage().
            return url;
        }

        String codeVerifier = requiresPKCE() ? CertificateManager.generateCodeVerifier() : null;
        String state = OAuth2PendingAuthorizations.register(api.getName(), codeVerifier);

        List<Map.Entry<String, String>> tmpParams = new ArrayList<>();
        tmpParams.add(Parameter.of("client_id", getActualClientId()));
        tmpParams.add(Parameter.of("redirect_uri", getActualRedirectUrl()));
        tmpParams.add(Parameter.of("response_type", "code"));
        if (getScope() != null) {
            tmpParams.add(Parameter.of("scope", getScope()));
        }
        tmpParams.add(Parameter.of("state", state));

        if (codeVerifier != null) {
            setUserAgent(null);
            tmpParams.add(Parameter.of("code_challenge", CertificateManager.generateCodeChallange(codeVerifier)));
            tmpParams.add(Parameter.of("code_challenge_method", "S256"));
        } else {
            authParameters.forEach((k, v) -> tmpParams.add(Parameter.of(k, v)));
        }

        return URLUtils.joinUrl(new URL(url), URLUtils.toStringParameters(tmpParams), Charset.defaultCharset()).toString();
    }

    public String getActualRedirectUrl() throws APIException {
        if (getRedirectUrl() != null) {
            return getRedirectUrl().getValue();
        }

        HttpURL httpUrl = api.getGatewayContext().getRedundancyManager().getAllHttpAddresses().getMasterAddresses().get(0);
        httpUrl.setPath("/system/" + AUTH_TYPE);
        // Only strip an explicit default port - a bare replace(":443", "") also mangled ports such
        // as 4430 or 44300.
        return httpUrl.toStringHTTPS().replaceFirst(":443(?=/|$)", "");
    }

    /**
     * @return null if no expiration has ever been recorded, otherwise whether the token is expired
     * (or within the refresh margin of expiring).
     */
    private Boolean hasExpired() throws APIException {
        String expirationDateStr = api.getVariables().getVariable(VARIABLE_EXPIRATION);
        try {
            Instant expiration = TokenExpiry.parse(expirationDateStr);
            if (expiration == null) {
                return null;
            }
            long margin = lastLifetimeSeconds > 0 ? Math.min(refreshMargin, lastLifetimeSeconds / 2) : refreshMargin;
            boolean expired = TokenExpiry.isExpired(expiration, margin);
            logger.debug("Expiration date: " + expirationDateStr + " (expired=" + expired + ")");
            return expired;
        } catch (Throwable ex) {
            throw new APIException("OAuth2: Error checking expiration date", ex);
        }
    }

    @Override
    public synchronized Map<String, Object> getHeadersMap() throws APIException {
        Map<String, Object> headersMap = new HashMap<>();
        if (requiresBearerAccessToken()) {
            headersMap.put("Authorization", "Bearer " + api.getVariables().getVariable(VARIABLE_BEARER_ACCESS_TOKEN));
        } else {
            headersMap.put("Authorization", api.getVariables().getVariable(VARIABLE_TOKEN_TYPE) + " " + api.getVariables().getVariable(VARIABLE_ACCESS_TOKEN));
        }
        return headersMap;
    }

    @Override
    public synchronized boolean isAuthorized() throws APIException {
        if (getGrantType().equals(GrantType.AUTHORIZATIONCODE)) {
            return api.getVariables().getVariable(VARIABLE_AUTHORIZATION_CODE) != null;
        }

        return true;
    }

    @Override
    public synchronized boolean isAuthenticated() throws APIException {
        Boolean hasExpired = hasExpired();
        if (getGrantType().equals(GrantType.AUTHORIZATIONCODE) && api.getVariables().getVariable(VARIABLE_AUTHORIZATION_CODE) == null) {
            throw new APIException("OAuth2: No authorization code");
        } else if (requiresTwoFactor() && api.getVariables().getVariable(VARIABLE_2FA_CODE_WAITING) != null) {
            api.setStatus(API.APIStatus.NEEDS_2FA_CODE);
            throw new APIException("OAuth2: Waiting for 2FA code");
        } else if (api.getVariables().getVariable(VARIABLE_ACCESS_TOKEN) == null) {
            return false;
        } else if (requiresBearerAccessToken() && api.getVariables().getVariable(VARIABLE_BEARER_ACCESS_TOKEN) == null) {
            return false;
        } else if (invalidated) {
            return false;
        } else if (hasExpired == null || hasExpired) {
            return false;
        }
        return true;
    }

    @Override
    public boolean invalidate() {
        // The API rejected the access token (revoked, rotated by another client, expired early...).
        // Force the next authenticate() to refresh (or re-run the grant) rather than trusting the
        // stored expiry.
        invalidated = true;
        return true;
    }

    private List<Map.Entry<String, String>> getParameters(boolean refresh) throws APIException {
        List<Map.Entry<String, String>> parameters = new ArrayList<>();

        // client_id stays in the body for every grant but client credentials, also with Basic (many providers,
        // e.g. SmartThings, document it in both places); client credentials sends it in the body only with body auth
        if (!getGrantType().equals(GrantType.CLIENTCREDENTIALS) || !basicClientAuth) {
            parameters.add(Parameter.of("client_id", getActualClientId()));
        }

        if (getGrantType().equals(GrantType.PASSWORD)) {
            parameters.add(Parameter.of("username", api.getVariables().getVariable(VARIABLE_USERNAME)));
            parameters.add(Parameter.of("password", api.getVariables().getVariable(VARIABLE_PASSWORD)));
        } else if (!basicClientAuth) {
            if (getActualClientSecret() != null) {
                parameters.add(Parameter.of("client_secret", getActualClientSecret()));
            }
        }

        if (refresh) {
            parameters.add(Parameter.of("refresh_token", api.getVariables().getVariable(VARIABLE_REFRESH_TOKEN)));
            parameters.add(Parameter.of("grant_type", GrantType.REFRESH.getType()));
        } else {
            parameters.add(Parameter.of("grant_type", getGrantType().getType()));

            if (getGrantType().equals(GrantType.AUTHORIZATIONCODE)) {
                parameters.add(Parameter.of("code", api.getVariables().getVariable(VARIABLE_AUTHORIZATION_CODE)));
                parameters.add(Parameter.of("redirect_uri", getActualRedirectUrl()));

                if (requiresPKCE()) {
                    parameters.add(Parameter.of("code_verifier", getCodeVerifier()));
                }
            }
        }

        // Previously never sent for client_credentials, which some providers (e.g. Azure AD's
        // "<resource>/.default") require.
        if (getScope() != null) {
            parameters.add(Parameter.of("scope", getScope()));
        }

        return parameters;
    }

    private void needsAuth() {
        // Batched into one persist/reload - see Variables.batchUpdate() for why.
        api.getVariables().batchUpdate(() -> {
            api.getVariables().clearVariable(OAuth2.VARIABLE_AUTHORIZATION_CODE);
            api.getVariables().clearVariable(OAuth2.VARIABLE_ACCESS_TOKEN);
            api.getVariables().clearVariable(OAuth2.VARIABLE_REFRESH_TOKEN);
            api.getVariables().clearVariable(OAuth2.VARIABLE_EXPIRATION);

            if (requiresBearerAccessToken()) {
                api.getVariables().clearVariable(OAuth2.VARIABLE_BEARER_ACCESS_TOKEN);
            }

            if (!api.getStatus().equals(API.APIStatus.NEEDS_2FA_CODE)) {
                api.setStatus(API.APIStatus.NEEDS_AUTHORIZATION);
                // pause(), not shutdown() - this API instance stays alive and current (no reload is
                // guaranteed to follow, e.g. if everything here was already cleared by a previous
                // call), so unregistering its health check/metrics via shutdown() would permanently
                // break the status the React UI reads for this API.
                api.pause();
                api.getVariables().clearVariable(OAuth2.VARIABLE_2FA_CODE);
                api.getVariables().clearVariable(OAuth2.VARIABLE_2FA_CODE_WAITING);
            }
        });
    }

    private void checkHeaders(RequestBuilder builder) {
        if (isRandomUserAgent()) {
            Map<String, Object> headers = new HashMap<>();
            checkHeaders(headers);
            builder.headers(headers);
        }
    }

    private void checkHeaders(Map<String, Object> headers) {
        if (isRandomUserAgent()) {
            if (userAgent == null) {
                userAgent = randomString(5);
            }
            headers.put("User-Agent", userAgent);
        }
    }

    private void setUserAgent(String userAgent) {
        this.userAgent = userAgent;
    }

    private static String randomString(int length) {
        int low = 97; // a-z
        int high = 122; // A-Z
        StringBuilder sb = new StringBuilder(length);
        Random random = new Random();
        for (int i = 0; i < length; i++) {
            sb.append((char) (low + (int) (random.nextFloat() * (high - low + 1))));
        }
        return sb.toString();
    }

    private String getBaseUrl(RawResponse res, String url) throws Exception {
        if (url == null || url.equals("")) {
            return res.url();
        } else {
            URI uri = new URI(res.url());
            return uri.getScheme() + "://" + uri.getHost() + url;
        }
    }

    /**
     * Scraping flow (pkce without authCode): the gateway itself fetches the provider's login page and
     * submits the configured username/password. Returns a captcha image if the provider demands one
     * (answered via setCaptchaCode()), otherwise null once the authorization code has been obtained.
     *
     * The code verifier is held in memory (via the pending-authorization registry) rather than
     * persisted up front: persisting it used to reload this API mid-flow, replacing this instance -
     * and with it the session/authBody that setCaptchaCode() depends on - before the user could
     * answer the captcha.
     */
    public byte[] getAuthorizationPage() throws Exception {
        setUserAgent(null);
        String codeVerifier = CertificateManager.generateCodeVerifier();
        pendingState = OAuth2PendingAuthorizations.register(api.getName(), codeVerifier);

        session = Requests.session();
        authRedirectUrl = startAuthorization();
        RequestBuilder builder = session.get(authRedirectUrl);
        authParams = new ArrayList<>();
        authParams.add(Parameter.of("client_id", getActualClientId()));
        authParams.add(Parameter.of("code_challenge", CertificateManager.generateCodeChallange(codeVerifier)));
        authParams.add(Parameter.of("code_challenge_method", "S256"));
        authParams.add(Parameter.of("redirect_uri", getActualRedirectUrl()));
        authParams.add(Parameter.of("response_type", "code"));
        if (getScope() != null) {
            authParams.add(Parameter.of("scope", getScope()));
        }
        authParams.add(Parameter.of("state", pendingState));
        builder.params(authParams);
        checkHeaders(builder);

        if (logger.isDebugEnabled()) {
            logger.debug(api.getName() + " request [method=" + Function.Method.GET.toString() + ", url=" + authRedirectUrl + ", body=none, params=" + Redact.entries(authParams) + "]");
        }

        RawResponse res = builder.send();
        boolean success = res.statusCode() >= 200 && res.statusCode() <= 299;
        String response = res.readToText();

        if (logger.isDebugEnabled()) {
            logger.debug(api.getName() + " response [statusCode=" + res.statusCode() + ", response=" + response + ", cookies=" + cookieNames(res) + "]");
        }

        if (success) {
            authBody = new HashMap<>();
            Document jsoupDocument = Jsoup.parse(response);

            authRedirectUrl = getBaseUrl(res, jsoupDocument.selectFirst("form").attr("action"));

            Elements hiddenElements = jsoupDocument.select("input[type=hidden]");
            for (Element hiddenElement : hiddenElements) {
                authBody.put(hiddenElement.attr("name"), hiddenElement.attr("value"));
            }
            authBody.put(getUsernameInput(), api.getVariables().getVariable(VARIABLE_USERNAME));
            authBody.put(getPasswordInput(), api.getVariables().getVariable(VARIABLE_PASSWORD));

            builder = session.post(authRedirectUrl);
            builder.body(authBody);
            builder.followRedirect(false);
            checkHeaders(builder);

            if (logger.isDebugEnabled()) {
                logger.debug(api.getName() + " request [method=" + Function.Method.POST.toString() + ", url=" + authRedirectUrl + ", body=" + redactedAuthBody() + "]");
            }

            res = builder.send();
            success = res.statusCode() >= 200 && res.statusCode() <= 299;

            if (logger.isDebugEnabled()) {
                logger.debug(api.getName() + " response [statusCode=" + res.statusCode() + ", cookies=" + cookieNames(res) + "]");
            }

            if (success) {
                if (requiresCaptcha()) {
                    builder = session.get(getCaptchaUrl().getValue());
                    checkHeaders(builder);

                    logger.debug(api.getName() + " request [method=" + Function.Method.GET.toString() + ", url=" + getCaptchaUrl().getValue() + ", params=none, body=none]");

                    res = builder.send();
                    success = res.statusCode() >= 200 && res.statusCode() <= 299;

                    if (success) {
                        return res.readToBytes();
                    } else {
                        throw new APIException("OAuth2: Failed to get captcha image");
                    }
                } else {
                    getAuthorizationCode(res);
                    return null;
                }
            } else if (res.statusCode() == 302) {
                getAuthorizationCode(res);
                return null;
            } else {
                throw new APIException("OAuth2: Failed to get authorization code");
            }
        } else {
            throw new APIException("OAuth2: Failed to get login page");
        }
    }

    /**
     * Stores a newly received authorization code (and the PKCE verifier of the attempt it belongs
     * to), discarding any tokens from a previous authorization, then restarts the API (it may be
     * paused waiting for authorization). The restarted instance exchanges the code on its next
     * execution.
     */
    public void setAuthorizationCode(String authorizationCode, String codeVerifier) {
        // Batched into one persist/reload - see Variables.batchUpdate() for why.
        api.getVariables().batchUpdate(() -> {
            api.getVariables().setVariable(OAuth2.VARIABLE_AUTHORIZATION_CODE, authorizationCode);
            if (codeVerifier != null) {
                api.getVariables().setVariable(OAuth2.VARIABLE_PKCE_CODE_VERIFIER, codeVerifier);
            }
            api.getVariables().clearVariable(OAuth2.VARIABLE_ACCESS_TOKEN);
            api.getVariables().clearVariable(OAuth2.VARIABLE_REFRESH_TOKEN);
            api.getVariables().clearVariable(OAuth2.VARIABLE_EXPIRATION);
            if (requiresBearerAccessToken()) {
                api.getVariables().clearVariable(OAuth2.VARIABLE_BEARER_ACCESS_TOKEN);
            }
        });
        // Auth state is persisted to the credentials resource, which (unlike the API's configuration)
        // doesn't reload the API by itself - restart it explicitly.
        api.getAPIManager().reloadAPI(api.getName());
    }

    /**
     * An authorization code the user pasted into the gateway UI (flows whose redirect doesn't reach
     * the gateway's callback servlet). Matched to the most recent attempt started for this API.
     */
    public void submitManualAuthorizationCode(String authorizationCode) throws APIException {
        if (authorizationCode == null || authorizationCode.isBlank()) {
            throw new APIException("OAuth2: Authorization code is empty");
        }
        Optional<OAuth2PendingAuthorizations.Pending> pending = OAuth2PendingAuthorizations.consumeLatest(api.getName());
        if (requiresPKCE() && pending.isEmpty()) {
            throw new APIException("OAuth2: No authorization in progress (or it expired) - open the authorization page again");
        }
        setAuthorizationCode(authorizationCode.trim(), pending.map(OAuth2PendingAuthorizations.Pending::codeVerifier).orElse(null));
    }

    public void setCaptchaCode(String captchaCode) throws APIException {
        if (session == null || authBody == null) {
            throw new APIException("OAuth2: No authorization in progress - click Authorize again");
        }
        try {
            authBody.put("captcha", captchaCode);
            RequestBuilder builder = session.post(authRedirectUrl);
            builder.params(authParams);
            builder.body(authBody);
            builder.followRedirect(false);
            checkHeaders(builder);

            if (logger.isDebugEnabled()) {
                logger.debug(api.getName() + " request [method=" + Function.Method.POST.toString() + ", url=" + authRedirectUrl + ", params=" + Redact.entries(authParams) + ", body=" + redactedAuthBody() + "]");
            }

            RawResponse res = builder.send();

            if (logger.isDebugEnabled()) {
                logger.debug(api.getName() + " response [statusCode=" + res.statusCode() + "]");
            }

            getAuthorizationCode(res);
        } catch (Throwable t) {
            logger.error("Error setting captcha code", t);
        }
    }

    private Map<String, String> parseLocationQuery(String location) throws URISyntaxException {
        URI uri = new URI(location);
        Map<String, String> params = new HashMap<>();
        String query = uri.getRawQuery();
        if (query == null) {
            return params;
        }
        for (String pair : query.split("&")) {
            int idx = pair.indexOf('=');
            String key = URLDecoder.decode(idx < 0 ? pair : pair.substring(0, idx), StandardCharsets.UTF_8);
            String value = idx < 0 ? "" : URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8);
            params.putIfAbsent(key, value);
        }
        return params;
    }

    private String redactedAuthBody() {
        Map<String, Object> copy = new LinkedHashMap<>(authBody);
        copy.computeIfPresent(getPasswordInput(), (k, v) -> "****");
        return Redact.map(copy);
    }

    private static String cookieNames(RawResponse res) {
        return res.cookies().stream().map(Cookie::name).collect(Collectors.joining(", ", "{", "}"));
    }

    public void getAuthorizationCode(RawResponse res) {
        try {
            String location = null;
            while (res.statusCode() == 302) {
                location = res.getHeader("Location");
                if (location != null && location.indexOf(getActualRedirectUrl()) != 0) {
                    location = getBaseUrl(res, location);

                    RequestBuilder builder = session.get(location);
                    builder.followRedirect(false);
                    checkHeaders(builder);

                    logger.debug(api.getName() + " request [method=" + Function.Method.GET.toString() + ", url=" + location + ", params=none, body=none]");
                    res = builder.send();
                    logger.debug(api.getName() + " response [statusCode=" + res.statusCode() + "]");
                } else {
                    break;
                }
            }

            Map<String, String> params = parseLocationQuery(location);
            if (params.containsKey("code")) {
                logger.debug("Found authorization code in redirect");
                String codeVerifier = OAuth2PendingAuthorizations.consume(pendingState)
                        .map(OAuth2PendingAuthorizations.Pending::codeVerifier).orElse(null);
                setAuthorizationCode(params.get("code"), codeVerifier);
            } else {
                logger.error("Couldn't find code in Location header: " + location);
            }
        } catch (Throwable t) {
            logger.error("Error getting authorization code", t);
        }
    }

    /** Outcome of a failed token-endpoint call. */
    private record TokenFailure(int statusCode, String error, String description) {
        boolean isPermanent() {
            // 400/401 are how token endpoints reject a grant or client (RFC 6749 5.2). Treat them as
            // permanent unless the body says otherwise; everything else (5xx, 429, 403, 404, ...)
            // is retried on the next execution without touching the stored tokens.
            return (statusCode == 400 || statusCode == 401) && (error == null || !TRANSIENT_ERRORS.contains(error));
        }

        @Override
        public String toString() {
            return "HTTP " + statusCode + (error != null ? " " + error : "") + (description != null ? " (" + description + ")" : "");
        }
    }

    private static TokenFailure tokenFailure(int statusCode, String body) {
        String error = null;
        String description = null;
        try {
            JSONObject obj = new JSONObject(body);
            error = obj.optString("error", null);
            description = obj.optString("error_description", null);
        } catch (Throwable ignored) {
            // Not a JSON error body.
        }
        return new TokenFailure(statusCode, error, description);
    }

    private TokenFailure getBearerAccessToken(VariableStore store) throws Exception {
        String url = getBearerAccessTokenUrl().getValue(store);
        RequestBuilder builder = session != null ? session.post(url) : api.getRequestBuilder(url, Function.Method.POST);

        Map<String, Object> headers = new HashMap<>();
        headers.put("Authorization", "Bearer " + api.getVariables().getVariable(VARIABLE_ACCESS_TOKEN));
        checkHeaders(headers);
        builder.headers(headers);

        List<Map.Entry<String, String>> params = new ArrayList<>();
        params.add(Parameter.of("grant_type", getBearerGrantType()));
        params.add(Parameter.of("client_id", getActualBearerClientId()));
        params.add(Parameter.of("client_secret", getActualBearerClientSecret()));
        builder.body(params);

        if (logger.isDebugEnabled()) {
            logger.debug(api.getName() + " request [method=" + Function.Method.POST.toString() + ", url=" + url + ", headers=" + Redact.map(headers) + ", params=none, body=" + Redact.entries(params) + "]");
        }

        RawResponse res = builder.send();
        int statusCode = res.statusCode();
        String response = res.readToText();
        logger.debug(api.getName() + " bearer token response [statusCode=" + statusCode + "]");

        if (statusCode >= 200 && statusCode <= 299) {
            JSONObject responseObj = new JSONObject(response);
            api.getVariables().setVariable(VARIABLE_BEARER_ACCESS_TOKEN, responseObj.getString("access_token"));
            return null;
        }
        return tokenFailure(statusCode, response);
    }

    /**
     * Calls the token endpoint once. On success the new tokens are stored and null is returned.
     *
     * @param refresh use the stored refresh token rather than the primary grant.
     * @param clearStaleRefreshToken when the response carries no refresh token, clear the stored one
     *                               (used after a rejected refresh token, so it isn't retried forever).
     */
    private TokenFailure requestToken(VariableStore store, boolean refresh, boolean clearStaleRefreshToken, boolean needs2FA) throws Exception {
        String url = getAccessTokenUrl().getValue(store);
        RequestBuilder builder = session != null ? session.post(url) : api.getRequestBuilder(url, Function.Method.POST);
        List<Map.Entry<String, String>> params = getParameters(refresh);

        Map<String, Object> headers = getHeaders().getHeadersMap(store);

        if (basicClientAuth) {
            String secret = getActualClientSecret();
            String auth = getActualClientId() + ":" + (secret == null ? "" : secret);
            headers.put("Authorization", "Basic " + new String(Base64.encodeBase64(auth.getBytes(StandardCharsets.UTF_8)), StandardCharsets.US_ASCII));
        }

        if (requiresTwoFactor() && !needs2FA) {
            headers.put("2fa-support", true);
            headers.put("2fa-code", api.getVariables().getVariable(VARIABLE_2FA_CODE));
        }

        checkHeaders(headers);
        builder.headers(headers);
        builder.body(params);

        if (logger.isDebugEnabled()) {
            logger.debug(api.getName() + " token request [method=" + Function.Method.POST.toString() + ", url=" + url + ", headers=" + Redact.map(headers) + ", body=" + Redact.entries(params) + "]");
        }

        RawResponse res = builder.send();
        int statusCode = res.statusCode();
        String response = res.readToText();

        if (statusCode < 200 || statusCode > 299) {
            TokenFailure failure = tokenFailure(statusCode, response);
            logger.debug(api.getName() + " token response failed: " + failure);
            return failure;
        }
        logger.debug(api.getName() + " token response [statusCode=" + statusCode + "]");

        JSONObject responseObj;
        String accessToken;
        String tokenType;
        long expiresIn;
        try {
            responseObj = new JSONObject(response);
            accessToken = responseObj.getString(getAccessTokenKey());
            tokenType = responseObj.optString("token_type", "Bearer");
            // expires_in is only RECOMMENDED by RFC 6749 - fall back to a configurable default rather
            // than failing (and, previously, discarding all tokens) when a provider omits it.
            expiresIn = responseObj.has("expires_in") ? responseObj.getLong("expires_in") : defaultExpiresIn;
        } catch (Throwable ex) {
            // A malformed success response doesn't mean the grant is bad - keep what we have.
            throw new APIException("OAuth2: Unexpected token response from " + url, ex);
        }

        String refreshToken = responseObj.optString("refresh_token", null);
        String expiration = TokenExpiry.fromNow(expiresIn);

        // Batched into one persist/reload - see Variables.batchUpdate() for why.
        api.getVariables().batchUpdate(() -> {
            api.getVariables().setVariable(VARIABLE_ACCESS_TOKEN, accessToken);
            api.getVariables().setVariable(VARIABLE_TOKEN_TYPE, tokenType);
            api.getVariables().setVariable(VARIABLE_EXPIRATION, expiration);

            if (refreshToken != null) {
                // Providers that rotate refresh tokens return a new one; others omit it and the
                // existing one stays valid.
                api.getVariables().setVariable(VARIABLE_REFRESH_TOKEN, refreshToken);
            } else if (clearStaleRefreshToken) {
                api.getVariables().clearVariable(VARIABLE_REFRESH_TOKEN);
            }

            api.getVariables().clearVariable(VARIABLE_2FA_CODE);
        });
        lastLifetimeSeconds = expiresIn;
        invalidated = false;
        return null;
    }

    @Override
    public void authenticate(VariableStore store) throws APIException {
        boolean needs2FA = requiresTwoFactor() && api.getVariables().getVariable(VARIABLE_2FA_CODE) == null;
        boolean haveRefreshToken = api.getVariables().getVariable(VARIABLE_REFRESH_TOKEN) != null;
        boolean wantsNewToken = invalidated || Boolean.TRUE.equals(hasExpired());
        boolean refresh = wantsNewToken && haveRefreshToken;

        TokenFailure failure;
        try {
            failure = requestToken(store, refresh, false, needs2FA);

            if (failure != null && refresh && failure.isPermanent() && !getGrantType().equals(GrantType.AUTHORIZATIONCODE)) {
                // The refresh token was rejected (expired/revoked), but for client_credentials and
                // password grants the gateway holds everything needed to just run the grant again -
                // no reason to make a human re-authorize.
                logger.info("OAuth2: refresh token rejected (" + failure + "), requesting a new token with the " + getGrantType().getType() + " grant");
                failure = requestToken(store, false, true, needs2FA);
            }

            if (failure == null && requiresBearerAccessToken()) {
                failure = getBearerAccessToken(store);
            }
        } catch (APIException ex) {
            throw ex;
        } catch (Exception ex) {
            // Network errors, timeouts, etc. - transient; keep the stored tokens and try again on the
            // next execution. (Previously some of these paths discarded every token and paused the
            // API until someone re-authorized it by hand.)
            throw new APIException("OAuth2: Error requesting token: " + ex.getMessage(), ex);
        }

        if (failure == null) {
            return;
        }

        if (failure.statusCode() == 412 && needs2FA) {
            api.getVariables().setVariable(VARIABLE_2FA_CODE_WAITING, "yes");
            api.setStatus(API.APIStatus.NEEDS_2FA_CODE);
            throw new APIException("OAuth2: Waiting for 2FA code");
        }

        if (failure.isPermanent()) {
            logger.warn("OAuth2: token request rejected (" + failure + ") - authorization required");
            needsAuth();
            throw new APIException("OAuth2: Need to authorize (" + failure + ")");
        }

        throw new APIException("OAuth2: Token request failed (" + failure + "), will retry on next execution");
    }

    public enum GrantType {
        AUTHORIZATIONCODE("authorization_code"),
        CLIENTCREDENTIALS("client_credentials"),
        PASSWORD("password"),
        REFRESH("refresh_token");

        private String type;

        GrantType(String type) {
            this.type = type;
        }

        public String getType() {
            return type;
        }
    }
}
