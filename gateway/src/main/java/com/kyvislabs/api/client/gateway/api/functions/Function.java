package com.kyvislabs.api.client.gateway.api.functions;

import com.kyvislabs.api.client.common.exceptions.APIException;
import com.kyvislabs.api.client.gateway.api.API;
import com.kyvislabs.api.client.gateway.api.Headers;
import com.kyvislabs.api.client.gateway.api.ValueString;
import com.kyvislabs.api.client.gateway.api.interfaces.VariableStore;
import com.kyvislabs.api.client.gateway.managers.TagBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class Function implements VariableStore {
    private Logger logger;
    private API api;
    private String name;
    private String tagPrefix;
    private ValueString url;
    private ValueString enabled;
    private Method method;
    private Headers headers;
    private List<Parameter> parameters;
    private Body body;
    private ResponseType responseType;
    private ResponseFormat responseFormat;
    private Schedule schedule;
    private Actions actions;
    private String depends;
    private boolean dependsAlways;
    private boolean redirectNoHeaders;
    private boolean hasExecuted;
    private List<Integer> allowedErrorCodes;
    private Map<String, Object> localVariables;
    private FunctionStatus status;
    private HttpSettings.Timeouts timeouts;
    private HttpSettings.Retry httpRetry;
    private Pagination pagination;
    // Most recent execution result, readable via system.api.getLastResult(). Always kept in memory;
    // also written to disk when the function sets cacheResult: true, so it survives a restart.
    private volatile LastResult lastResult;
    private boolean cacheResult;
    private int cacheMaxBytes;

    public Function(API api, String name) {
        this(api, name, null);
    }

    public Function(API api, String name, String tagPrefix) {
        this.logger = LoggerFactory.getLogger(String.format("API.%s.Function.%s", api.getName(), (tagPrefix == null ? "" : (tagPrefix.replace("/", ".") + ".")) + name));
        this.api = api;
        this.name = name;
        this.tagPrefix = tagPrefix;
        this.responseFormat = new ResponseFormat(this);
        this.actions = new Actions(this);
        this.body = new Body(this);
        this.headers = new Headers(api);
        this.localVariables = new ConcurrentHashMap<>();
        this.hasExecuted = false;
        this.allowedErrorCodes = Collections.synchronizedList(new ArrayList<>());
    }

    public void parse(Integer version, Map yamlMap) throws APIException {
        parse(version, yamlMap, false);
    }

    public void parse(Integer version, Map yamlMap, boolean skipUrlCheck) throws APIException {
        try {
            if (!skipUrlCheck) {
                if (!yamlMap.containsKey("url")) {
                    throw new APIException("Missing URL");
                }
                url = ValueString.parseValueString(api, yamlMap, "url", true);
            } else {
                url = null;
            }

            // Optional on/off switch, read each time the function is about to run (e.g. "{{var::useEvents}}").
            enabled = ValueString.parseValueString(api, yamlMap, "enabled", false);
            method = Method.valueOf(yamlMap.getOrDefault("method", "get").toString().toUpperCase());
            headers.parse(version, yamlMap);
            parameters = Parameter.parseParameters(this.getApi(), version, yamlMap);
            body.parse(version, yamlMap);
            responseType = ResponseType.valueOf(yamlMap.getOrDefault("responseType", "none").toString().toUpperCase());
            responseFormat.parse(version, yamlMap);
            schedule = Schedule.parseSchedule(this, yamlMap);
            actions.parse(version, yamlMap);

            depends = (String) yamlMap.getOrDefault("depends", null);
            dependsAlways = false;
            if (depends == null) {
                depends = (String) yamlMap.getOrDefault("dependsAlways", null);
                if (depends != null) {
                    dependsAlways = true;
                }
            }

            redirectNoHeaders = (boolean) yamlMap.getOrDefault("redirectNoHeaders", false);
            timeouts = HttpSettings.parseTimeouts(yamlMap);
            httpRetry = HttpSettings.parseRetry(yamlMap);
            pagination = Pagination.parse(yamlMap);
            cacheResult = Boolean.parseBoolean(yamlMap.getOrDefault("cacheResult", "false").toString());
            cacheMaxBytes = Integer.parseInt(yamlMap.getOrDefault("cacheMaxBytes", String.valueOf(LastResult.DEFAULT_MAX_BYTES)).toString());

            if (yamlMap.containsKey("allowedErrorCodes")) {
                List codesList = (List) yamlMap.get("allowedErrorCodes");
                for (Object codesObj : codesList) {
                    Map codesMap = (Map) codesObj;
                    allowedErrorCodes.add((Integer) codesMap.get("code"));
                }
            }

            if (!skipUrlCheck) {
                registerUDTs();
            }
        } catch (Throwable ex) {
            throw new APIException("Error parsing function '" + name + "': " + ex.getMessage(), ex);
        }
    }

    public void startup() throws APIException {
        try {
            logger.debug("Starting up");

            initTags();

            if (getSchedule() != null) {
                getSchedule().schedule(logger, this);
            }
        } catch (Throwable ex) {
            throw new APIException("Error starting up function '" + name + "': " + ex.getMessage(), ex);
        }
    }

    public void shutdown() {
        logger.debug("Shutting down");
        if (getSchedule() != null) {
            getSchedule().shutdown();
        }
        getActions().shutdown();
    }

    public synchronized API getApi() {
        return api;
    }

    public synchronized String getName() {
        return name;
    }

    public synchronized String getPrefix() {
        return tagPrefix;
    }

    public synchronized String getLoggerName() {
        return (getPrefix() == null ? "" : (getPrefix().replace("/", ".") + ".")) + getName();
    }

    public synchronized ValueString getUrl() {
        return url;
    }

    public synchronized ValueString getEnabled() {
        return enabled;
    }

    /**
     * Whether the function may run now. No `enabled` setting means always. Otherwise its value (a value string, so
     * a variable or a handler value) must not be empty, "false", "0", "no" or "off"; a value that can't be worked
     * out counts as off.
     */
    public boolean isEnabled(VariableStore store) {
        ValueString e = getEnabled();
        if (e == null) {
            return true;
        }
        try {
            String v = e.getValue(store);
            if (v == null) {
                return false;
            }
            v = v.trim().toLowerCase();
            return !(v.isEmpty() || v.equals("false") || v.equals("0") || v.equals("no") || v.equals("off"));
        } catch (Throwable ex) {
            logger.debug("Could not read the enabled setting: " + ex.getMessage());
            return false;
        }
    }

    public synchronized Method getMethod() {
        return method;
    }

    public synchronized Headers getHeaders() {
        return headers;
    }

    public synchronized List<Parameter> getParameters() {
        return parameters;
    }

    public synchronized Body getBody() {
        return body;
    }

    public synchronized ResponseType getResponseType() {
        return responseType;
    }

    public synchronized ResponseFormat getResponseFormat() {
        return responseFormat;
    }

    public synchronized Schedule getSchedule() {
        return schedule;
    }

    public synchronized Actions getActions() {
        return actions;
    }

    public synchronized String getDepends() {
        return depends;
    }

    public synchronized boolean isDependsAlways() {
        return dependsAlways;
    }

    /** How to fetch every page of a paged list, or null for a single request. */
    public synchronized Pagination getPagination() {
        return pagination;
    }

    public synchronized boolean isRedirectNoHeaders() {
        return redirectNoHeaders;
    }

    /** Function-level timeouts on top of the API-level ones already set by API.getRequestBuilder(). */
    public void applyTimeouts(net.dongliu.requests.RequestBuilder builder) {
        HttpSettings.Timeouts own = timeouts;
        if (own != null) {
            own.apply(builder);
        }
    }

    /** This function's httpRetry, else the API's, else null (no automatic retry). */
    public HttpSettings.Retry getEffectiveHttpRetry() {
        HttpSettings.Retry own = httpRetry;
        return own != null ? own : api.getHttpRetry();
    }

    /** Key identifying this function's cached result on disk (unique within the API). */
    public String getCacheKey() {
        return getLoggerName();
    }

    public void recordResult(LastResult result) {
        LastResult stored = result.truncatedTo(cacheMaxBytes);
        lastResult = stored;
        if (cacheResult) {
            try {
                ResultStore.write(api.getGatewayContext().getSystemManager().getDataDir(), api.getName(), getCacheKey(), stored);
            } catch (Throwable t) {
                logger.warn("Error persisting last result", t);
            }
        }
    }

    public LastResult getLastResult() {
        LastResult result = lastResult;
        if (result == null && cacheResult) {
            try {
                result = ResultStore.read(api.getGatewayContext().getSystemManager().getDataDir(), api.getName(), getCacheKey());
                if (result != null) {
                    lastResult = result;
                }
            } catch (Throwable t) {
                logger.warn("Error reading persisted last result", t);
            }
        }
        return result;
    }

    public synchronized List<Integer> getAllowedErrorCodes() {
        return allowedErrorCodes;
    }

    public synchronized boolean isHasExecuted() {
        return hasExecuted;
    }

    public synchronized void setHasExecuted() {
        this.hasExecuted = true;
    }

    public synchronized Map<String, Object> getLocalVariables() {
        return localVariables;
    }

    private String getTagPrefix() {
        String prefix = getPrefix();
        if (prefix == null) {
            prefix = "Functions";
        }
        return String.format("%s/%s/%s", api.getName(), prefix, getName());
    }

    public Date getNextExecution() {
        if (getSchedule() != null) {
            return getSchedule().getNextDate();
        }

        return null;
    }

    private void registerUDTs() throws APIException {
        try {
            TagBuilder builder = TagBuilder.createUDTInstance("Functions/Status", String.format("%s/Status", getTagPrefix()));
            api.getTagManager().registerUDT(builder.build());
        } catch (Throwable ex) {
            throw new APIException("Error registering UDT instance", ex);
        }
    }

    private void initTags() {
        updateStatusTag("State", State.PENDING.getDisplay());
        setStatus(FunctionStatus.UNKNOWN);

        if (getSchedule() != null) {
            updateStatusTag("Schedule", getSchedule().toString());
        }
    }

    public synchronized void setStatus(FunctionStatus status) {
        this.status = status;
        updateStatusTag("Status", status.getDisplay());
    }

    public synchronized FunctionStatus getStatus() {
        return status == null ? FunctionStatus.UNKNOWN : status;
    }

    public void updateStatusTag(String tag, Object value) {
        api.getTagManager().tagUpdate(String.format("%s/Status/%s", getTagPrefix(), tag), value);
    }

    @Override
    public synchronized String getStoreName() {
        return name;
    }

    @Override
    public void setVariable(String name, Object value) {
        getLocalVariables().put(name, value);
    }

    @Override
    public synchronized Object getVariable(String name) throws APIException {
        if (getLocalVariables().containsKey(name)) {
            return getLocalVariables().get(name);
        }

        throw new APIException("Variable '" + name + "' doesn't exist");
    }

    public Integer callBlocking(VariableStore store) {
        return (new FunctionExecutor(logger, this, store)).call();
    }

    /** Runs the function on the calling thread and returns this execution's result. */
    public LastResult callForResult(VariableStore store) {
        return (new FunctionExecutor(logger, this, store)).executeForResult();
    }

    public void executeBlocking(VariableStore store) {
        (new FunctionExecutor(logger, this, store)).run();
    }

    public void executeAsync(VariableStore store) {
        api.getGatewayContext().getExecutionManager().executeOnce(new FunctionExecutor(logger, this, store));
    }

    public enum Method {
        GET,
        POST,
        PUT,
        DELETE,
        HEAD,
        PATCH
    }

    public enum ResponseType {
        NONE("none"),
        JSON("application/json"),
        XML("text/xml"),
        BYTES("application/octet-stream");

        private String contentType;

        ResponseType(String contentType) {
            this.contentType = contentType;
        }

        public String getContentType() {
            return contentType;
        }
    }

    public enum State {
        PENDING("Pending"),
        RUNNING("Running");

        private String display;

        State(String display) {
            this.display = display;
        }

        public String getDisplay() {
            return display;
        }
    }

    public enum FunctionStatus {
        UNKNOWN("Unknown"),
        SUCCESS("Success"),
        FAILED("Failed"),
        DISABLED("Disabled"),
        TRIAL_EXPIRED("Trial Expired");

        private String display;

        FunctionStatus(String display) {
            this.display = display;
        }

        public String getDisplay() {
            return display;
        }
    }
}
