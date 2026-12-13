package com.kyvislabs.api.client.gateway.managers;

import com.inductiveautomation.ignition.common.resourcecollection.PushException;
import com.inductiveautomation.ignition.common.sqltags.model.types.DataType;
import com.inductiveautomation.ignition.common.tags.config.CollisionPolicy;
import com.inductiveautomation.ignition.gateway.config.DecodedResource;
import com.inductiveautomation.ignition.gateway.config.ModifiedResource;
import com.inductiveautomation.ignition.gateway.config.NamedResourceHandler;
import com.inductiveautomation.ignition.gateway.config.ResourceTypeMeta;
import com.inductiveautomation.ignition.gateway.dataroutes.HttpMethod;
import com.inductiveautomation.ignition.gateway.dataroutes.PermissionType;
import com.inductiveautomation.ignition.gateway.dataroutes.RouteGroup;
import com.inductiveautomation.ignition.gateway.model.GatewayContext;
import com.inductiveautomation.ignition.gateway.secrets.Plaintext;
import com.inductiveautomation.ignition.gateway.secrets.SecretConfig;
import com.kyvislabs.api.client.common.exceptions.APIException;
import com.kyvislabs.api.client.gateway.GatewayHook;
import com.kyvislabs.api.client.gateway.api.API;
import com.kyvislabs.api.client.gateway.api.Variables;
import com.kyvislabs.api.client.gateway.api.authentication.OAuth2;
import com.kyvislabs.api.client.gateway.api.authentication.OAuth2Servlet;
import com.kyvislabs.api.client.gateway.api.functions.actions.actions.StoreFileAction;
import com.kyvislabs.api.client.gateway.api.functions.actions.actions.StoreFileServlet;
import com.kyvislabs.api.client.gateway.api.webhooks.Webhook;
import com.kyvislabs.api.client.gateway.api.webhooks.WebhookServlet;
import com.kyvislabs.api.client.gateway.records.APICredentials;
import com.kyvislabs.api.client.gateway.records.APIResource;
import com.kyvislabs.api.client.gateway.records.ResourceTypes;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.FileInputStream;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

public class APIManager {
    private final Logger logger = LoggerFactory.getLogger("API.Manager");

    // Initialization-on-demand holder: the JVM guarantees Holder.INSTANCE is created lazily (only
    // once get() is first called) and exactly once, with no explicit synchronization needed here -
    // unlike the previous "if (_INSTANCE == null) { _INSTANCE = new APIManager(); }", which could
    // construct two different instances (each with its own apiConfigurations map, locks, etc.) if
    // get() were ever called concurrently by two threads before the first call completed.
    private static class Holder {
        private static final APIManager INSTANCE = new APIManager();
    }

    public static APIManager get() {
        return Holder.INSTANCE;
    }

    private GatewayContext gatewayContext;
    private TagManager tagManager;
    private Map<String, API> apiConfigurations;
    private KeyStore keyStore;
    private APIResourceHandler resourceHandler;
    private CredentialsResourceHandler credentialsHandler;
    // One lock per API name so updateResource()'s read-modify-write can't race with itself. Two
    // functions on independent scheduled-executor threads (e.g. an OAuth2 token refresh and a
    // variable clear) can both call updateResource() for the same API at once; without this,
    // NamedResourceHandler.modify()'s optimistic-concurrency push can see a stale signature and
    // throw PushException ("signature mismatch"), silently dropping whichever update loses the race.
    private final Map<String, Object> resourceUpdateLocks = new ConcurrentHashMap<>();

    public APIManager() {
        tagManager = new TagManager();
        apiConfigurations = new ConcurrentHashMap<>();
    }

    public void setGatewayContext(GatewayContext gatewayContext) {
        this.gatewayContext = gatewayContext;

        try {
            keyStore = KeyStore.getInstance("pkcs12");
            Path path = Paths.get(gatewayContext.getSystemManager().getDataDir().toURI())
                    .getParent().resolve("webserver").resolve("ssl.pfx");
            File sslPfx = new File(path.toString());
            // Only used by APIs that opt in with useGatewayCertificate: true.
            try (FileInputStream in = new FileInputStream(sslPfx)) {
                keyStore.load(in, "ignition".toCharArray());
            }
        } catch (Throwable t) {
            logger.debug("Gateway SSL keystore not available (only needed for useGatewayCertificate): " + t.getMessage());
            keyStore = null;
        }

        tagManager.init(this.gatewayContext);
    }

    public void startup() throws Exception {
        logger.debug("Starting up");
        tagManager.startup();
        registerUDTs();

        gatewayContext.getWebResourceManager().addServlet(OAuth2.AUTH_TYPE, OAuth2Servlet.class);
        gatewayContext.getWebResourceManager().addServlet(Webhook.SERVLET_PATH, WebhookServlet.class);
        gatewayContext.getWebResourceManager().addServlet(StoreFileAction.SERVLET_PATH, StoreFileServlet.class);

        // Credentials first, so each API's runtime auth state is available when it starts below.
        credentialsHandler = new CredentialsResourceHandler(gatewayContext, ResourceTypes.CREDENTIALS_RESOURCE_TYPE_META);
        credentialsHandler.startup();

        resourceHandler = new APIResourceHandler(gatewayContext, ResourceTypes.API_RESOURCE_TYPE_META);
        resourceHandler.startup();

        // Start all currently registered APIs
        for (DecodedResource<APIResource> resource : resourceHandler.getResources()) {
            apiAddAndStartup(resource.name(), resource.config());
        }
    }

    private void registerUDTs() throws Exception {
        TagBuilder builder = TagBuilder.createUDTDefinition("Functions/Status");
        builder.addMember("ResponseCode", DataType.Int4);
        builder.addMember("LastExecution", DataType.DateTime);
        builder.addMember("LastSuccess", DataType.DateTime);
        builder.addMember("NextExecution", DataType.DateTime);
        builder.addMember("Response", DataType.String);
        builder.addMember("Schedule", DataType.String);
        builder.addMember("State", DataType.String);
        builder.addMember("Status", DataType.String);
        builder.addMember("LastExecutionDuration", DataType.Int8);
        builder.addMember("LastExecutionSetupDuration", DataType.Int8);
        builder.addMember("LastExecutionCallDuration", DataType.Int8);
        builder.addMember("LastExecutionProcessDuration", DataType.Int8);
        // MergeOverwrite, not Ignore: a definition saved by an older version gains new members.
        tagManager.registerUDT(builder.build(), CollisionPolicy.MergeOverwrite);
    }

    public void shutdown() {
        logger.debug("Shutting down");

        if (resourceHandler != null) {
            try {
                resourceHandler.shutdown();
            } catch (Throwable ex) {
                logger.error("Error shutting down resource handler", ex);
            }
        }

        if (credentialsHandler != null) {
            try {
                credentialsHandler.shutdown();
            } catch (Throwable ex) {
                logger.error("Error shutting down credentials handler", ex);
            }
        }

        for (API api : apiConfigurations.values()) {
            try {
                api.shutdown();
            } catch (Throwable ex) {
                logger.error("Error shutting down " + api.getName(), ex);
            }
        }

        try {
            tagManager.shutdown();
        } catch (Throwable ex) {
            logger.error("Error shutting down tag manager", ex);
        }

        // Unregister the servlets added in startup(). Without this, restarting or upgrading the module
        // without restarting the gateway left the old classloader's servlets mounted (or collided on
        // re-registration).
        for (String servletPath : new String[]{OAuth2.AUTH_TYPE, Webhook.SERVLET_PATH, StoreFileAction.SERVLET_PATH}) {
            try {
                gatewayContext.getWebResourceManager().removeServlet(servletPath);
            } catch (Throwable ex) {
                logger.warn("Error removing servlet '" + servletPath + "'", ex);
            }
        }

        apiConfigurations.clear();
    }

    private void apiAddAndStartup(String name, APIResource resource) {
        try {
            logger.debug("Starting up API '" + name + "'");
            API api = new API(this, name, resource);
            api.startup();
            apiConfigurations.put(name, api);
        } catch (Throwable ex) {
            logger.error("Error starting up " + name, ex);
        }
    }

    public String getAPIStatus(String name) {
        if (apiConfigurations.containsKey(name)) {
            return apiConfigurations.get(name).getStatusDisplay();
        }
        return "Unknown";
    }

    public GatewayContext getGatewayContext() {
        return gatewayContext;
    }

    public TagManager getTagManager() {
        return tagManager;
    }

    public KeyStore getKeyStore() {
        return keyStore;
    }

    public API getAPI(String name) throws APIException {
        if (apiConfigurations.containsKey(name)) {
            return apiConfigurations.get(name);
        }
        throw new APIException("API '" + name + "' doesn't exist");
    }

    /**
     * Persists a change to an API's resource (e.g. an updated variable or webhook key) back to the
     * ConfigurationManager, so it survives a gateway restart. This will asynchronously trigger
     * {@link APIResourceHandler#onResourceUpdated}, which reloads the affected API from the new resource.
     */
    public void updateResource(String name, UnaryOperator<APIResource> mutator) {
        Object lock = resourceUpdateLocks.computeIfAbsent(name, n -> new Object());
        synchronized (lock) {
            final int maxAttempts = 5;
            try {
                for (int attempt = 1; attempt <= maxAttempts; attempt++) {
                    Optional<DecodedResource<APIResource>> existing = resourceHandler.findResource(name);
                    if (existing.isEmpty()) {
                        logger.warn("Cannot persist resource update for '" + name + "' - resource not found");
                        return;
                    }

                    APIResource updated = mutator.apply(existing.get().config());
                    try {
                        // modify() can fail two ways: a synchronous PushException (signature already
                        // known stale), or the returned future completing exceptionally later (the
                        // conflict is only discovered during the actual async commit). Waiting here
                        // with .get() lets both be caught and retried by the same loop - previously
                        // only the synchronous case was retried, and an async failure was just logged
                        // and dropped with no retry, silently losing the change under exactly the kind
                        // of write contention this loop exists to handle.
                        resourceHandler.modify(name, updated).get(15, TimeUnit.SECONDS);
                        return;
                    } catch (PushException ex) {
                        if (attempt == maxAttempts) {
                            logger.error("Error persisting updated resource for '" + name + "' after " + maxAttempts + " attempts", ex);
                            return;
                        }
                        logger.debug("Signature conflict persisting resource for '" + name + "', retrying (attempt " + attempt + " of " + maxAttempts + ")");
                    } catch (ExecutionException ex) {
                        Throwable cause = ex.getCause();
                        if (cause instanceof PushException && attempt < maxAttempts) {
                            logger.debug("Signature conflict persisting resource for '" + name + "', retrying (attempt " + attempt + " of " + maxAttempts + ")");
                            continue;
                        }
                        logger.error("Error persisting updated resource for '" + name + "'" + (attempt == maxAttempts ? " after " + maxAttempts + " attempts" : ""), cause != null ? cause : ex);
                        return;
                    } catch (TimeoutException | InterruptedException ex) {
                        logger.error("Timed out persisting updated resource for '" + name + "'", ex);
                        return;
                    }
                }
            } catch (Throwable ex) {
                logger.error("Error persisting updated resource for '" + name + "'", ex);
            }
        }
    }

    /**
     * The runtime auth state persisted for {@code name}, if any - see {@link APICredentials}.
     */
    public Optional<APICredentials> findCredentials(String name) {
        if (credentialsHandler == null) {
            return Optional.empty();
        }
        return credentialsHandler.findResource(name).map(DecodedResource::config);
    }

    /**
     * Persists runtime auth state for an API (creating its credentials resource on first use). Unlike
     * {@link #updateResource}, this does NOT reload the API - the change is to a separate resource
     * type that only {@link CredentialsResourceHandler} listens to - but it still syncs to a redundant
     * backup like any other config resource.
     */
    public void updateCredentials(String name, UnaryOperator<APICredentials> mutator) {
        Object lock = resourceUpdateLocks.computeIfAbsent("credentials:" + name, n -> new Object());
        synchronized (lock) {
            final int maxAttempts = 5;
            for (int attempt = 1; attempt <= maxAttempts; attempt++) {
                try {
                    Optional<DecodedResource<APICredentials>> existing = credentialsHandler.findResource(name);
                    if (existing.isEmpty()) {
                        APICredentials created = mutator.apply(new APICredentials(new ArrayList<>()));
                        credentialsHandler.create(name, created).get(15, TimeUnit.SECONDS);
                    } else {
                        APICredentials updated = mutator.apply(existing.get().config());
                        credentialsHandler.modify(name, updated).get(15, TimeUnit.SECONDS);
                    }
                    return;
                } catch (PushException ex) {
                    if (attempt == maxAttempts) {
                        logger.error("Error persisting credentials for '" + name + "' after " + maxAttempts + " attempts", ex);
                        return;
                    }
                    logger.debug("Conflict persisting credentials for '" + name + "', retrying (attempt " + attempt + " of " + maxAttempts + ")");
                } catch (ExecutionException ex) {
                    Throwable cause = ex.getCause();
                    if (cause instanceof PushException && attempt < maxAttempts) {
                        logger.debug("Conflict persisting credentials for '" + name + "', retrying (attempt " + attempt + " of " + maxAttempts + ")");
                        continue;
                    }
                    logger.error("Error persisting credentials for '" + name + "'", cause != null ? cause : ex);
                    return;
                } catch (Throwable ex) {
                    logger.error("Error persisting credentials for '" + name + "'", ex);
                    return;
                }
            }
        }
    }

    private void deleteCredentialsAsync(String name) {
        gatewayContext.getExecutionManager().executeOnce(() -> {
            Object lock = resourceUpdateLocks.computeIfAbsent("credentials:" + name, n -> new Object());
            synchronized (lock) {
                try {
                    if (credentialsHandler.findResource(name).isPresent()) {
                        credentialsHandler.delete(name).get(15, TimeUnit.SECONDS);
                    }
                } catch (Throwable ex) {
                    // E.g. on a redundant backup, where the primary's own delete is what syncs over.
                    logger.debug("Could not delete credentials for '" + name + "': " + ex.getMessage());
                }
            }
        });
    }

    private void renameCredentialsAsync(String oldName, String newName) {
        gatewayContext.getExecutionManager().executeOnce(() -> {
            Optional<APICredentials> existing = findCredentials(oldName);
            if (existing.isEmpty()) {
                return;
            }
            updateCredentials(newName, current -> existing.get());
            deleteCredentialsAsync(oldName);
        });
    }

    /**
     * Restarts an API from its current resource. Previously, every runtime variable change reloaded
     * the API as a side effect; now that auth state no longer does, user-driven auth steps that need
     * the API to start over (a new authorization code, a 2FA code) call this explicitly.
     */
    public void reloadAPI(String name) {
        gatewayContext.getExecutionManager().executeOnce(() -> {
            try {
                Optional<DecodedResource<APIResource>> resource = resourceHandler.findResource(name);
                if (resource.isEmpty()) {
                    return;
                }
                API old = apiConfigurations.remove(name);
                if (old != null) {
                    old.shutdown();
                }
                apiAddAndStartup(name, resource.get().config());
            } catch (Throwable ex) {
                logger.error("Error reloading API '" + name + "'", ex);
            }
        });
    }

    /**
     * Custom routes for actions on a running API instance (variables, certificate, OAuth2) that
     * aren't simple resource-field edits, and so don't go through the generic resource CRUD routes.
     * Mounted under /data/{mountPathAlias}/... - see GatewayHook.getMountPathAlias().
     */
    public void addRoutes(RouteGroup routes) {
        routes.newRoute("/api/v1/variables/:name").handler((requestContext, httpServletResponse) -> {
            try {
                API api = getAPI(requestContext.getParameter("name"));
                // Hidden variables (internal/auth-flow state - tokens, PKCE verifiers, etc.) are never
                // shown, matching the user-facing intent of "hidden" - neither editable nor read-only.
                List<Variables.VariableInfo> all = api.getVariables().getAllVariables().stream()
                        .filter(v -> !v.hidden())
                        .collect(Collectors.toList());
                List<Variables.VariableInfo> editable = all.stream()
                        .filter(Variables.VariableInfo::required)
                        .collect(Collectors.toList());
                List<Variables.VariableInfo> readOnly = all.stream()
                        .filter(v -> !v.required())
                        .collect(Collectors.toList());
                return new VariablesResponse(editable, readOnly);
            } catch (APIException ex) {
                httpServletResponse.sendError(HttpServletResponse.SC_NOT_FOUND, ex.getMessage());
                return null;
            } catch (Throwable t) {
                logger.error("Error getting variables", t);
                httpServletResponse.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, t.toString());
                return null;
            }
        }).method(HttpMethod.GET).requirePermission(PermissionType.READ).type(RouteGroup.TYPE_JSON).renderer(GatewayHook.GSON::toJson).mount();

        routes.newRoute("/api/v1/variables/:name").handler((requestContext, httpServletResponse) -> {
            try {
                API api = getAPI(requestContext.getParameter("name"));
                VariableUpdate[] updates = GatewayHook.GSON.fromJson(requestContext.readBody(), VariableUpdate[].class);
                // Batched into one persist/reload - see Variables.batchUpdate() for why. Without this,
                // saving several variables at once (the common case here, since the UI always resends
                // every non-sensitive editable variable) triggered one reload per variable, and a
                // reload mid-loop could swap in a freshly-reloaded instance that races the remaining
                // iterations still writing to the old one.
                api.getVariables().batchUpdate(() -> {
                    for (VariableUpdate update : updates) {
                        api.getVariables().setVariable(update.key(), update.value());
                    }
                });
                return Map.of("success", true);
            } catch (APIException ex) {
                httpServletResponse.sendError(HttpServletResponse.SC_NOT_FOUND, ex.getMessage());
                return null;
            } catch (Throwable t) {
                logger.error("Error updating variables", t);
                httpServletResponse.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, t.toString());
                return null;
            }
        }).method(HttpMethod.POST).requirePermission(PermissionType.WRITE).type(RouteGroup.TYPE_JSON).renderer(GatewayHook.GSON::toJson).mount();

        routes.newRoute("/api/v1/certificate/:name").handler((requestContext, httpServletResponse) -> {
            try {
                API api = getAPI(requestContext.getParameter("name"));
                APIResource.APICertificate cert = api.getResource().certificate();
                return new CertificateInfo(
                        cert != null ? cert.certificate() : "",
                        cert != null && cert.privateKey() != null
                );
            } catch (APIException ex) {
                httpServletResponse.sendError(HttpServletResponse.SC_NOT_FOUND, ex.getMessage());
                return null;
            } catch (Throwable t) {
                logger.error("Error getting certificate", t);
                httpServletResponse.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, t.toString());
                return null;
            }
        }).method(HttpMethod.GET).requirePermission(PermissionType.READ).type(RouteGroup.TYPE_JSON).renderer(GatewayHook.GSON::toJson).mount();

        routes.newRoute("/api/v1/certificate/:name").handler((requestContext, httpServletResponse) -> {
            try {
                API api = getAPI(requestContext.getParameter("name"));
                CertificateUpdate update = GatewayHook.GSON.fromJson(requestContext.readBody(), CertificateUpdate.class);

                SecretConfig privateKey;
                if (update.privateKey() != null) {
                    try (Plaintext plaintext = Plaintext.fromString(update.privateKey())) {
                        privateKey = SecretConfig.embedded(api.getGatewayContext().getSystemEncryptionService().encryptToJson(plaintext));
                    }
                } else {
                    APIResource.APICertificate existing = api.getResource().certificate();
                    privateKey = existing != null ? existing.privateKey() : null;
                }

                APIResource.APICertificate newCert = new APIResource.APICertificate(update.certificate(), privateKey);
                api.persistResource(current -> new APIResource(
                        current.enabled(), current.configuration(), current.variables(), newCert
                ));
                return Map.of("success", true);
            } catch (APIException ex) {
                httpServletResponse.sendError(HttpServletResponse.SC_NOT_FOUND, ex.getMessage());
                return null;
            } catch (Throwable t) {
                logger.error("Error updating certificate", t);
                httpServletResponse.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, t.toString());
                return null;
            }
        }).method(HttpMethod.PUT).requirePermission(PermissionType.WRITE).type(RouteGroup.TYPE_JSON).renderer(GatewayHook.GSON::toJson).mount();

        routes.newRoute("/api/v1/oauth2/:name").handler((requestContext, httpServletResponse) -> {
            try {
                API api = getAPI(requestContext.getParameter("name"));
                if (!(api.getAuthType().getAuthType() instanceof OAuth2 authType)) {
                    return Map.of("enabled", false);
                }
                return new OAuth2Status(
                        true,
                        // .name() (e.g. "AUTHORIZATIONCODE") matches the enum constant, not .getType()
                        // (the OAuth2 wire-format string, e.g. "authorization_code") - the drawer
                        // compares against the constant name, so sending the wire-format string here
                        // made every conditional block in APIOAuth2Drawer fail to match and rendered
                        // an empty drawer regardless of the API's actual grant type.
                        authType.getGrantType() != null ? authType.getGrantType().name() : null,
                        authType.requiresPKCE(),
                        authType.requiresAuthCode(),
                        authType.requiresCaptcha(),
                        authType.requiresTwoFactor(),
                        // Deliberately no authorization URL here: building one starts an
                        // authorization attempt (new single-use state + PKCE verifier), which a
                        // read-only GET must not do - see the authorize-url route below.
                        authType.getGrantType() == OAuth2.GrantType.AUTHORIZATIONCODE ? authType.getActualRedirectUrl() : null
                );
            } catch (APIException ex) {
                httpServletResponse.sendError(HttpServletResponse.SC_NOT_FOUND, ex.getMessage());
                return null;
            } catch (Throwable t) {
                logger.error("Error getting OAuth2 status", t);
                httpServletResponse.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, t.toString());
                return null;
            }
        }).method(HttpMethod.GET).requirePermission(PermissionType.READ).type(RouteGroup.TYPE_JSON).renderer(GatewayHook.GSON::toJson).mount();

        routes.newRoute("/api/v1/oauth2/:name/authorize-url").handler((requestContext, httpServletResponse) -> {
            try {
                OAuth2 authType = getOAuth2(requestContext.getParameter("name"));
                if (authType.getGrantType() != OAuth2.GrantType.AUTHORIZATIONCODE) {
                    throw new APIException("OAuth2: authorization URL only applies to the authorization code grant");
                }
                return new OAuth2AuthorizeUrl(authType.startAuthorization());
            } catch (APIException ex) {
                httpServletResponse.sendError(HttpServletResponse.SC_NOT_FOUND, ex.getMessage());
                return null;
            } catch (Throwable t) {
                logger.error("Error starting OAuth2 authorization", t);
                httpServletResponse.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, t.toString());
                return null;
            }
        }).method(HttpMethod.POST).requirePermission(PermissionType.WRITE).type(RouteGroup.TYPE_JSON).renderer(GatewayHook.GSON::toJson).mount();

        routes.newRoute("/api/v1/oauth2/:name/authorize").handler((requestContext, httpServletResponse) -> {
            try {
                OAuth2 authType = getOAuth2(requestContext.getParameter("name"));
                byte[] captchaBytes = authType.getAuthorizationPage();
                return new OAuth2AuthorizeResult(captchaBytes != null ? Base64.getEncoder().encodeToString(captchaBytes) : null);
            } catch (APIException ex) {
                httpServletResponse.sendError(HttpServletResponse.SC_NOT_FOUND, ex.getMessage());
                return null;
            } catch (Throwable t) {
                logger.error("Error authorizing API", t);
                httpServletResponse.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, t.toString());
                return null;
            }
        }).method(HttpMethod.POST).requirePermission(PermissionType.WRITE).type(RouteGroup.TYPE_JSON).renderer(GatewayHook.GSON::toJson).mount();

        routes.newRoute("/api/v1/oauth2/:name/auth-code").handler((requestContext, httpServletResponse) -> {
            try {
                OAuth2 authType = getOAuth2(requestContext.getParameter("name"));
                CodeRequest body = GatewayHook.GSON.fromJson(requestContext.readBody(), CodeRequest.class);
                authType.submitManualAuthorizationCode(body.code());
                return Map.of("success", true);
            } catch (APIException ex) {
                httpServletResponse.sendError(HttpServletResponse.SC_BAD_REQUEST, ex.getMessage());
                return null;
            } catch (Throwable t) {
                logger.error("Error saving authorization code", t);
                httpServletResponse.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, t.toString());
                return null;
            }
        }).method(HttpMethod.POST).requirePermission(PermissionType.WRITE).type(RouteGroup.TYPE_JSON).renderer(GatewayHook.GSON::toJson).mount();

        routes.newRoute("/api/v1/oauth2/:name/captcha-code").handler((requestContext, httpServletResponse) -> {
            try {
                OAuth2 authType = getOAuth2(requestContext.getParameter("name"));
                CodeRequest body = GatewayHook.GSON.fromJson(requestContext.readBody(), CodeRequest.class);
                authType.setCaptchaCode(body.code());
                return Map.of("success", true);
            } catch (APIException ex) {
                httpServletResponse.sendError(HttpServletResponse.SC_BAD_REQUEST, ex.getMessage());
                return null;
            } catch (Throwable t) {
                logger.error("Error saving captcha code", t);
                httpServletResponse.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, t.toString());
                return null;
            }
        }).method(HttpMethod.POST).requirePermission(PermissionType.WRITE).type(RouteGroup.TYPE_JSON).renderer(GatewayHook.GSON::toJson).mount();

        routes.newRoute("/api/v1/oauth2/:name/2fa-code").handler((requestContext, httpServletResponse) -> {
            try {
                API api = getAPI(requestContext.getParameter("name"));
                CodeRequest body = GatewayHook.GSON.fromJson(requestContext.readBody(), CodeRequest.class);
                // Batched into one persist/reload - see Variables.batchUpdate() for why.
                api.getVariables().batchUpdate(() -> {
                    api.getVariables().setVariable(OAuth2.VARIABLE_2FA_CODE, body.code());
                    api.getVariables().clearVariable(OAuth2.VARIABLE_2FA_CODE_WAITING);
                });
                // Auth state no longer reloads the API on its own (see APICredentials) - restart it so
                // it picks up the change from a clean state.
                reloadAPI(api.getName());
                return Map.of("success", true);
            } catch (APIException ex) {
                httpServletResponse.sendError(HttpServletResponse.SC_NOT_FOUND, ex.getMessage());
                return null;
            } catch (Throwable t) {
                logger.error("Error saving 2FA code", t);
                httpServletResponse.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, t.toString());
                return null;
            }
        }).method(HttpMethod.POST).requirePermission(PermissionType.WRITE).type(RouteGroup.TYPE_JSON).renderer(GatewayHook.GSON::toJson).mount();

        routes.newRoute("/api/v1/oauth2/:name/2fa-reset").handler((requestContext, httpServletResponse) -> {
            try {
                API api = getAPI(requestContext.getParameter("name"));
                // Batched into one persist/reload - see Variables.batchUpdate() for why.
                api.getVariables().batchUpdate(() -> {
                    api.getVariables().clearVariable(OAuth2.VARIABLE_2FA_CODE);
                    api.getVariables().clearVariable(OAuth2.VARIABLE_2FA_CODE_WAITING);
                });
                // Auth state no longer reloads the API on its own (see APICredentials) - restart it so
                // it picks up the change from a clean state.
                reloadAPI(api.getName());
                return Map.of("success", true);
            } catch (APIException ex) {
                httpServletResponse.sendError(HttpServletResponse.SC_NOT_FOUND, ex.getMessage());
                return null;
            } catch (Throwable t) {
                logger.error("Error resetting 2FA", t);
                httpServletResponse.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, t.toString());
                return null;
            }
        }).method(HttpMethod.POST).requirePermission(PermissionType.WRITE).type(RouteGroup.TYPE_JSON).renderer(GatewayHook.GSON::toJson).mount();
    }

    private OAuth2 getOAuth2(String apiName) throws APIException {
        API api = getAPI(apiName);
        if (api.getAuthType().getAuthType() instanceof OAuth2 authType) {
            return authType;
        }
        throw new APIException("API '" + apiName + "' is not configured for OAuth2");
    }

    private record VariablesResponse(List<Variables.VariableInfo> editable, List<Variables.VariableInfo> readOnly) {}
    private record VariableUpdate(String key, String value) {}
    private record CertificateInfo(String certificate, boolean hasPrivateKey) {}
    private record CertificateUpdate(String certificate, String privateKey) {}
    private record OAuth2Status(boolean enabled, String grantType, boolean requiresPKCE, boolean requiresAuthCode,
                                 boolean requiresCaptcha, boolean requiresTwoFactor, String redirectUrl) {}
    private record OAuth2AuthorizeUrl(String authorizationUrl) {}
    private record OAuth2AuthorizeResult(String captchaImageBase64) {}
    private record CodeRequest(String code) {}

    /**
     * Handles add/update/remove notifications from ConfigurationManager.
     */
    private class APIResourceHandler extends NamedResourceHandler<APIResource> {

        APIResourceHandler(GatewayContext gatewayContext, ResourceTypeMeta<APIResource> meta) {
            super(gatewayContext, meta);
        }

        @Override
        public boolean isRenameAware() {
            return true;
        }

        @Override
        public void onResourceAdded(DecodedResource<APIResource> resource) {
            logger.debug("API resource added: " + resource.name());
            apiAddAndStartup(resource.name(), resource.config());
        }

        @Override
        public void onResourceUpdated(ModifiedResource<APIResource> modified) {
            String name = modified.newResource().name();
            logger.debug("API resource updated: " + name);

            // Shutdown the old instance if it exists
            String oldName = modified.oldResource() != null ? modified.oldResource().name() : name;
            if (!oldName.equals(name)) {
                renameCredentialsAsync(oldName, name);
            }
            if (apiConfigurations.containsKey(oldName)) {
                try {
                    apiConfigurations.get(oldName).shutdown();
                    apiConfigurations.remove(oldName);
                } catch (Throwable ex) {
                    logger.error("Error shutting down old instance of " + oldName, ex);
                }
            }

            apiAddAndStartup(name, modified.newResource().config());
        }

        @Override
        public void onResourceRemoved(DecodedResource<APIResource> resource) {
            String name = resource.name();
            logger.debug("API resource removed: " + name);
            deleteCredentialsAsync(name);
            if (apiConfigurations.containsKey(name)) {
                try {
                    API api = apiConfigurations.get(name);
                    api.markDeleted();
                    api.shutdown();
                    apiConfigurations.remove(name);
                } catch (Throwable ex) {
                    logger.error("Error shutting down " + name, ex);
                }
            }
        }
    }

    /**
     * Applies credentials changes that didn't come from the running API instance itself - most
     * importantly a redundant peer's token refresh arriving via config sync - to that instance's
     * in-memory variables, without reloading it.
     */
    private class CredentialsResourceHandler extends NamedResourceHandler<APICredentials> {

        CredentialsResourceHandler(GatewayContext gatewayContext, ResourceTypeMeta<APICredentials> meta) {
            super(gatewayContext, meta);
        }

        private void apply(String name, APICredentials credentials) {
            API api = apiConfigurations.get(name);
            if (api != null && credentials != null) {
                api.getVariables().applyRuntimeState(credentials);
            }
        }

        @Override
        public void onResourceAdded(DecodedResource<APICredentials> resource) {
            apply(resource.name(), resource.config());
        }

        @Override
        public void onResourceUpdated(ModifiedResource<APICredentials> modified) {
            apply(modified.newResource().name(), modified.newResource().config());
        }
    }
}
