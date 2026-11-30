package com.kyvislabs.api.client.gateway.api;

import com.codahale.metrics.MetricRegistry;
import com.codahale.metrics.health.HealthCheck;
import com.inductiveautomation.ignition.common.model.values.QualityCode;
import com.inductiveautomation.ignition.common.tags.model.TagPath;
import com.inductiveautomation.ignition.gateway.metrics.MetricBuilder;
import com.inductiveautomation.ignition.gateway.model.GatewayContext;
import com.inductiveautomation.ignition.gateway.secrets.Plaintext;
import com.inductiveautomation.ignition.gateway.secrets.Secret;
import com.inductiveautomation.ignition.gateway.tags.managed.WriteHandler;
import com.kyvislabs.api.client.gateway.api.functions.Function;
import com.kyvislabs.api.client.gateway.api.functions.HttpSettings;
import com.kyvislabs.api.client.gateway.managers.APIManager;
import com.kyvislabs.api.client.gateway.managers.CertificateManager;
import com.kyvislabs.api.client.gateway.managers.TagManager;
import com.kyvislabs.api.client.gateway.records.APIResource;
import net.dongliu.requests.RequestBuilder;
import net.dongliu.requests.Requests;
import net.dongliu.requests.Session;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.yaml.snakeyaml.Yaml;

import java.security.KeyStore;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;

public class API implements WriteHandler {
    private static final Yaml yaml = new Yaml();

    private Logger logger;
    private APIManager apiManager;
    private String name;
    private APIResource resource;
    private Variables variables;
    private AuthType authType;
    private Headers headers;
    private Session session;
    private boolean httpsVerification, httpsCertificates, useGatewayCertificate;
    private HttpSettings.Timeouts timeouts;
    private HttpSettings.Retry httpRetry;
    private KeyStore keyStore;
    private String certificate, privateKey;
    private Webhooks webhooks;
    private Functions functions;
    private APIStatus status;

    public API(APIManager apiManager, String name, APIResource resource) {
        this.apiManager = apiManager;
        this.name = name;
        this.resource = resource;
        this.logger = LoggerFactory.getLogger("API." + name);
        this.variables = new Variables(this);
        this.authType = new AuthType(this);
        this.headers = new Headers(this);
        this.webhooks = new Webhooks(this);
        this.functions = new Functions(this);
        loadConfiguration();
        registerMetrics();
    }

    /**
     * Registers per-instance health checks/gauges so the ConfigurationManager REST routes surface live
     * status in the generic list/find responses (see ResourceTypes.buildStatusDelegate). Mirrors the
     * MetricBuilder/HealthCheckRegistry pattern used elsewhere for per-instance resource status.
     */
    private void registerMetrics() {
        getGatewayContext().getHealthCheckRegistry().register(getMetricName(name, "status"), new HealthCheck() {
            @Override
            protected Result check() {
                APIStatus s = getStatus();
                return s == APIStatus.RUNNING ? Result.healthy(s.getDisplay()) : Result.unhealthy(s.getDisplay());
            }
        });

        MetricRegistry metricRegistry = getGatewayContext().getMetricRegistry();
        new MetricBuilder().registry(metricRegistry).name(getMetricName(name, "functions.running")).description("Functions Running").getOrAddGauge(() -> functions.getStatusCounts().running());
        new MetricBuilder().registry(metricRegistry).name(getMetricName(name, "functions.unknown")).description("Functions Unknown").getOrAddGauge(() -> functions.getStatusCounts().unknown());
        new MetricBuilder().registry(metricRegistry).name(getMetricName(name, "functions.failed")).description("Functions Failed").getOrAddGauge(() -> functions.getStatusCounts().failed());
        new MetricBuilder().registry(metricRegistry).name(getMetricName(name, "webhooks.running")).description("Webhooks Running").getOrAddGauge(() -> webhooks.getStatusCounts().running());
        new MetricBuilder().registry(metricRegistry).name(getMetricName(name, "webhooks.waiting")).description("Webhooks Waiting").getOrAddGauge(() -> webhooks.getStatusCounts().waiting());
        new MetricBuilder().registry(metricRegistry).name(getMetricName(name, "webhooks.failed")).description("Webhooks Failed").getOrAddGauge(() -> webhooks.getStatusCounts().failed());
    }

    private void unregisterMetrics() {
        getGatewayContext().getHealthCheckRegistry().unregister(getMetricName(name, "status"));

        MetricRegistry metricRegistry = getGatewayContext().getMetricRegistry();
        metricRegistry.remove(getMetricName(name, "functions.running"));
        metricRegistry.remove(getMetricName(name, "functions.unknown"));
        metricRegistry.remove(getMetricName(name, "functions.failed"));
        metricRegistry.remove(getMetricName(name, "webhooks.running"));
        metricRegistry.remove(getMetricName(name, "webhooks.waiting"));
        metricRegistry.remove(getMetricName(name, "webhooks.failed"));
    }

    /**
     * Metric name pattern shared with ResourceTypes.buildStatusDelegate, which templates the
     * instance name in with "%s" - keep the segment order/keys in sync between the two.
     */
    public static String getMetricName(String apiName, String metric) {
        return MetricRegistry.name("com.kyvislabs.api.client.api", apiName, metric);
    }

    private void loadConfiguration() {
        String config = resource.configuration();
        logger.debug("Loading configuration: " + config);
        Map yamlMap = yaml.load(config);
        if (yamlMap == null) {
            setStatus(APIStatus.EMPTY_CONFIGURATION);
        } else {
            setStatus(APIStatus.INITIALIZING);

            try {
                Integer version = Integer.valueOf(yamlMap.getOrDefault("version", 1).toString());

                authType.parse(version, yamlMap);

                if (authType.requiresSession() || Boolean.valueOf(yamlMap.getOrDefault("session", "false").toString())) {
                    session = Requests.session();
                }

                httpsVerification = Boolean.valueOf(yamlMap.getOrDefault("httpsVerification", "true").toString());
                timeouts = HttpSettings.parseTimeouts(yamlMap);
                httpRetry = HttpSettings.parseRetry(yamlMap);
                httpsCertificates = Boolean.valueOf(yamlMap.getOrDefault("httpsCertificates", "false").toString());
                // Opt-in only: presenting the gateway's own web server certificate as a TLS client
                // certificate hands the gateway's identity to whatever third party asks for one.
                // It used to be sent by default to every API that requested a client certificate.
                useGatewayCertificate = Boolean.valueOf(yamlMap.getOrDefault("useGatewayCertificate", "false").toString());

                if (httpsCertificates) {
                    APIResource.APICertificate cert = resource.certificate();
                    if (cert == null || cert.certificate() == null || cert.certificate().isEmpty()
                            || cert.privateKey() == null) {
                        setStatus(APIStatus.MISSING_CERTIFICATE);
                    } else {
                        try {
                            String privKeyStr;
                            try (Plaintext plaintext = Secret.create(getGatewayContext(), cert.privateKey()).getPlaintext()) {
                                privKeyStr = plaintext.getAsString();
                            }
                            if (privKeyStr == null || privKeyStr.isEmpty()) {
                                setStatus(APIStatus.MISSING_CERTIFICATE);
                            } else {
                                certificate = cert.certificate();
                                privateKey = privKeyStr;
                                this.keyStore = CertificateManager.loadKeyStore(certificate, privateKey, Optional.empty());
                            }
                        } catch (Throwable t) {
                            this.keyStore = null;
                            logger.error("Error creating certificate keystore", t);
                        }
                    }
                }

                headers.parse(version, yamlMap);
                variables.parse(version, yamlMap);
                webhooks.parse(version, yamlMap);
                functions.parse(version, yamlMap);

                authType.initializeVariables();
                if (!variables.initComplete()) {
                    setStatus(APIStatus.MISSING_VARIABLES);
                } else if (!getStatus().equals(APIStatus.MISSING_CERTIFICATE)) {
                    setStatus(APIStatus.INITIALIZED);
                }
            } catch (Throwable ex) {
                setStatus(APIStatus.FAULTED);
                logger.error("Error loading configuration: " + ex.getMessage(), ex);
            }
        }
    }

    public void startup() {
        logger.debug("Starting up");

        try {
            if (!resource.enabled()) {
                setStatus(APIStatus.DISABLED);
                functions.disable();
                webhooks.disable();
            } else if (resource.enabled() && getStatus().equals(APIStatus.INITIALIZED)) {
                if (!getAuthType().isAuthorized()) {
                    setStatus(APIStatus.NEEDS_AUTHORIZATION);
                } else {
                    setStatus(APIStatus.STARTING);
                    webhooks.startup();
                    functions.startup();
                    setStatus(APIStatus.RUNNING);
                }
            }
        } catch (Throwable ex) {
            setStatus(APIStatus.FAULTED);
            logger.error("Error starting up: " + ex.getMessage(), ex);
        }
    }

    /**
     * Stops functions/webhooks without unregistering this instance's health check/metrics - use this
     * (not shutdown()) when the API instance itself stays alive and current (e.g. OAuth2 losing
     * authorization mid-run), so the status/health data the React UI reads keeps working. shutdown()
     * is for real teardown - this API is being replaced by a reload or permanently removed.
     */
    public void pause() {
        webhooks.shutdown();
        functions.shutdown();
    }

    public void shutdown() {
        logger.debug("Shutting down");
        pause();
        try {
            unregisterMetrics();
        } catch (Throwable ex) {
            logger.error("Error unregistering metrics", ex);
        }
    }

    /**
     * Called when this API's resource has been permanently deleted (as opposed to shutdown() being
     * called as part of a normal edit/reload cycle) - writes a final Status tag value so it doesn't
     * just freeze at whatever it last was, then shuts down normally. Must be called before shutdown().
     */
    public void markDeleted() {
        setStatus(APIStatus.DELETED);
    }

    public synchronized String getName() {
        return name;
    }

    public synchronized APIResource getResource() {
        return resource;
    }

    /**
     * Persists a change to this API's resource (e.g. an updated variable or webhook key) so it
     * survives a gateway restart. Note this will trigger an async reload of this API instance.
     */
    public APIManager getAPIManager() {
        return apiManager;
    }

    public void persistResource(UnaryOperator<APIResource> mutator) {
        apiManager.updateResource(name, mutator);
    }

    public synchronized String getStatusDisplay() {
        return status.getDisplay();
    }

    public synchronized APIStatus getStatus() {
        return status == null ? APIStatus.INITIALIZING : status;
    }

    public synchronized void setStatus(APIStatus status) {
        this.status = status;
        updateStatusTag("Status", status.getDisplay());
    }

    public synchronized GatewayContext getGatewayContext() {
        return apiManager.getGatewayContext();
    }

    public synchronized TagManager getTagManager() {
        return apiManager.getTagManager();
    }

    public synchronized Variables getVariables() {
        return variables;
    }

    public synchronized Headers getHeaders() {
        return headers;
    }

    public synchronized AuthType getAuthType() {
        return authType;
    }

    public synchronized Session getSession() {
        return session;
    }

    public synchronized boolean isHttpsVerification() {
        return httpsVerification;
    }

    public synchronized boolean isHttpsCertificates() {
        return httpsCertificates;
    }

    public synchronized KeyStore getKeyStore() {
        return keyStore;
    }

    public synchronized HttpSettings.Timeouts getTimeouts() {
        return timeouts;
    }

    public synchronized HttpSettings.Retry getHttpRetry() {
        return httpRetry;
    }

    public synchronized Webhooks getWebhooks() {
        return webhooks;
    }

    public synchronized Functions getFunctions() {
        return functions;
    }

    private String getTagPrefix() {
        return String.format("%s", getName());
    }

    public void updateStatusTag(String tag, Object value) {
        getTagManager().tagUpdate(String.format("%s/%s", getTagPrefix(), tag), value);
    }

    public RequestBuilder getRequestBuilder(String url, Function.Method method) {
        RequestBuilder builder = null;
        Session session = getSession();
        if (session == null) {
            switch (method) {
                case POST: builder = Requests.post(url); break;
                case PUT: builder = Requests.put(url); break;
                case DELETE: builder = Requests.delete(url); break;
                case HEAD: builder = Requests.head(url); break;
                case PATCH: builder = Requests.patch(url); break;
                default: builder = Requests.get(url); break;
            }
        } else {
            switch (method) {
                case POST: builder = session.post(url); break;
                case PUT: builder = session.put(url); break;
                case DELETE: builder = session.delete(url); break;
                case HEAD: builder = session.head(url); break;
                case PATCH: builder = session.patch(url); break;
                default: builder = session.get(url); break;
            }
        }

        if (!isHttpsVerification()) {
            builder.verify(false);
        }

        // API-wide timeouts (also used by the auth flows' token requests); a function can override
        // them via Function.applyTimeouts().
        HttpSettings.Timeouts apiTimeouts = getTimeouts();
        if (apiTimeouts != null) {
            apiTimeouts.apply(builder);
        }

        if (isHttpsCertificates() && getKeyStore() != null) {
            builder.keyStore(getKeyStore());
        } else if (useGatewayCertificate && apiManager.getKeyStore() != null) {
            builder.keyStore(apiManager.getKeyStore());
        }

        return builder;
    }

    @Override
    public QualityCode write(TagPath tagPath, Object o) {
        try {
            getTagManager().tagUpdate(tagPath.toStringFull(), o);
            return QualityCode.Good;
        } catch (Throwable ex) {
            logger.error("Error in write handler for '" + tagPath.toStringFull() + "'", ex);
            return QualityCode.Error;
        }
    }

    public enum APIStatus {
        DISABLED("Disabled"),
        EMPTY_CONFIGURATION("Empty Configuration"),
        MISSING_CERTIFICATE("Missing Certificate"),
        MISSING_VARIABLES("Missing Variables"),
        INITIALIZING("Initializing"),
        INITIALIZED("Initialized"),
        FAULTED("Faulted"),
        STARTING("Starting"),
        TRIAL_EXPIRED("Trial Expired"),
        NEEDS_AUTHORIZATION("Needs Authorization"),
        NEEDS_2FA_CODE("Needs 2FA Code"),
        RUNNING("Running"),
        DELETED("Deleted");

        private final String display;

        APIStatus(String display) {
            this.display = display;
        }

        public String getDisplay() {
            return display;
        }
    }
}
