package com.kyvislabs.api.client.gateway.api.functions.actions.actions;

import com.kyvislabs.api.client.common.exceptions.APIException;
import com.kyvislabs.api.client.gateway.api.ValueString;
import com.kyvislabs.api.client.gateway.api.functions.Function;
import com.kyvislabs.api.client.gateway.api.functions.FunctionExecutor;
import com.kyvislabs.api.client.gateway.api.functions.HandlerVariableStore;
import com.kyvislabs.api.client.gateway.api.functions.Retry;
import com.kyvislabs.api.client.gateway.api.functions.actions.Action;
import com.kyvislabs.api.client.gateway.api.functions.actions.condition.Case;
import com.kyvislabs.api.client.gateway.api.interfaces.VariableStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public class FunctionAction extends Action {
    public static final String ACTION = "function";

    private Logger logger;
    private String trueFunction, falseFunction;
    private FunctionTypeEnum type;
    private ValueString items;
    private List<VariableAction> variables;
    private Case condition;
    private Retry retry;

    public FunctionAction(Function function) {
        super(function);
        this.logger = LoggerFactory.getLogger(String.format("API.%s.Function.%s.Action.Function", function.getApi().getName(), function.getLoggerName()));
    }

    @Override
    public void parse(Integer version, Map yamlMap) throws APIException {
        super.parse(version, yamlMap);

        this.type = FunctionTypeEnum.valueOf(yamlMap.getOrDefault("type", "direct").toString().toUpperCase());

        if (type.equals(FunctionTypeEnum.DIRECT) && !yamlMap.containsKey("function")) {
            throw new APIException("Function missing");
        }

        if (type.equals(FunctionTypeEnum.CONDITION) && !yamlMap.containsKey("trueFunction")) {
            throw new APIException("True function missing");
        }

        if (yamlMap.containsKey("function")) {
            this.trueFunction = (String) yamlMap.getOrDefault("function", null);
            this.falseFunction = null;
        } else {
            this.trueFunction = (String) yamlMap.getOrDefault("trueFunction", null);
            this.falseFunction = (String) yamlMap.getOrDefault("falseFunction", null);
        }

        this.items = ValueString.parseItemsValueString(function.getApi(), yamlMap);
        this.variables = VariableAction.parseVariables(version, yamlMap, this);

        condition = null;
        if (type.equals(FunctionTypeEnum.CONDITION)) {
            condition = new Case(logger, function);
            condition.parse(version, yamlMap);
        }

        retry = Retry.parseRetry(function, yamlMap);
    }

    private synchronized String getTrueFunction() {
        return trueFunction;
    }

    private synchronized String getFalseFunction() {
        return falseFunction;
    }

    private synchronized ValueString getItems() {
        return items;
    }

    private synchronized List<VariableAction> getVariables() {
        return variables;
    }

    public synchronized FunctionTypeEnum getType() {
        return type;
    }

    public synchronized Case getCondition() {
        return condition;
    }

    public synchronized Retry getRetry() {
        return retry;
    }

    @Override
    public void handleResponse(VariableStore store, int statusCode, String contentType, String response) throws APIException {
        boolean conditionFailed = false;
        try {
            for (String item : getItems().getValues(store, response)) {
                if (getType().equals(FunctionTypeEnum.DIRECT)) {
                    executeFunction(store, response, item, getTrueFunction());
                } else if (getType().equals(FunctionTypeEnum.CONDITION)) {
                    if (getCondition().matches(store, response, item)) {
                        executeFunction(store, response, item, getTrueFunction());

                        if (getRetry() != null) {
                            getRetry().clearExecutionCount();
                        }
                    } else {
                        if (getFalseFunction() != null) {
                            executeFunction(store, response, item, getFalseFunction());
                        }
                        conditionFailed = true;
                    }
                }
            }
        } catch (Throwable ex) {
            throw new APIException("Error handling function action", ex);
        }

        // At most one retry per response - previously one was scheduled per failing item, each
        // re-running the whole parent function.
        if (conditionFailed && getRetry() != null) {
            scheduleRetry(store);
        }
    }

    /**
     * Re-runs the function this action belongs to (e.g. polling until a job reports "done") with the
     * same inputs it was originally called with. Previously the retry was handed this action's own
     * child-call variables instead of the parent's inputs.
     */
    private void scheduleRetry(VariableStore store) {
        Retry retry = getRetry();
        if (!retry.tryAcquireAttempt()) {
            logger.warn("Condition still not met after " + retry.getMax() + " retries of function '" + function.getName() + "' - giving up until its next execution");
            return;
        }
        logger.debug("Condition not met, retrying function '" + function.getName() + "' in " + retry
                + " (attempt " + retry.getExecutionCount() + " of " + retry.getMax() + ")");
        retry.schedule(function.getApi().getGatewayContext().getScheduledExecutorService(),
                new FunctionExecutor(logger, function, store));
    }

    @Override
    public void shutdown() {
        if (getRetry() != null) {
            getRetry().shutdown();
        }
    }

    private void executeFunction(VariableStore store, String response, String item, String functionName) throws APIException {
        // A fresh map per call: this action used to keep one shared map (cleared and refilled on every
        // call), so concurrent executions of the same function - or a retry still holding a reference
        // to it - read each other's variables. HashMap (not ConcurrentHashMap) because a variable may
        // legitimately resolve to null.
        Map<String, Object> callVariables = new HashMap<>();
        for (VariableAction variable : getVariables()) {
            callVariables.put(variable.getName(), variable.getValue(store, response, item));
        }

        if (logger.isDebugEnabled()) {
            logger.debug("Handling function action with [function=" + functionName + ", variables=" + callVariables.keySet().stream()
                    .map(key -> key + "=" + callVariables.get(key))
                    .collect(Collectors.joining(", ", "{", "}")) + "]");
        }

        function.getApi().getFunctions().getFunction(functionName).executeBlocking(new HandlerVariableStore(callVariables));
    }

    public enum FunctionTypeEnum {
        DIRECT,
        CONDITION;
    }
}
