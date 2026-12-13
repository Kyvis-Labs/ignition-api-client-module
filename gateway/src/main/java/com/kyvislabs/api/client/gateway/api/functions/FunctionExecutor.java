package com.kyvislabs.api.client.gateway.api.functions;

import com.kyvislabs.api.client.common.exceptions.APIException;
import com.kyvislabs.api.client.gateway.api.API;
import com.kyvislabs.api.client.gateway.api.authentication.Redact;
import com.kyvislabs.api.client.gateway.api.interfaces.VariableStore;
import net.dongliu.requests.HttpHeaders;
import net.dongliu.requests.RawResponse;
import net.dongliu.requests.RequestBuilder;
import net.dongliu.requests.StatusCodes;
import net.dongliu.requests.exception.RequestsException;
import net.dongliu.requests.exception.TooManyRedirectsException;
import org.apache.commons.codec.binary.Base64;
import org.slf4j.Logger;

import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

public class FunctionExecutor implements Runnable, Callable<Integer> {
    private Logger logger;
    private Function function;
    private VariableStore store;
    private long startTime;
    private LastResult result;
    private boolean skipped;

    public FunctionExecutor(Logger logger, Function function, VariableStore store) {
        this.logger = logger;
        this.function = function;
        this.store = store;
    }

    private int _execute() throws APIException {
        API api = function.getApi();

        long setupStartTime = System.currentTimeMillis();
        if (function.getDepends() != null) {
            Function dependsFunction = api.getFunctions().getFunction(function.getDepends());
            if (function.isDependsAlways() || !dependsFunction.isHasExecuted()) {
                dependsFunction.executeBlocking(store);
            }
        }

        Map<String, Object> headers = api.getHeaders().getHeadersMap(store);
        headers.putAll(api.getAuthType().getHeadersMap());
        headers.putAll(function.getHeaders().getHeadersMap(store));
        headers.putAll(function.getBody().getHeadersMap());

        String url = function.getUrl().getValue(store);
        RequestBuilder builder = function.getApi().getRequestBuilder(url, function.getMethod());
        function.applyTimeouts(builder);
        builder.headers(headers);
        List<net.dongliu.requests.Parameter<Object>> params = Parameter.getParameters(function.getParameters(), store);
        Pagination pagination = function.getPagination();
        if (pagination != null) {
            params = pagination.withParams(params, 0);
        }
        builder.params(params);
        String body = function.getBody().build(builder, store);

        if (function.isRedirectNoHeaders()) {
            builder.followRedirect(false);
        }

        long setupEndTime = System.currentTimeMillis();

        if (logger.isDebugEnabled()) {
            // Header/param values are redacted by name (Authorization, *token*, *secret*, ...) and
            // rendered null-safely - a null header/param value used to NPE here and abort the request.
            logger.debug(function.getApi().getName() + " request [method=" + function.getMethod().toString() + ", url=" + url
                    + ", headers=" + Redact.map(headers) + ", params=" + Redact.entries(params) + ", body=" + body + "]");
        }

        long callStartTime = System.currentTimeMillis();

        RawResponse res = sendWithRetry(builder);
        int statusCode = res.statusCode();

        if (function.isRedirectNoHeaders() && isRedirect(statusCode)) {
            boolean found = false;
            int redirectTimes = 0;
            final int maxRedirectTimes = 5;
            while (redirectTimes++ < maxRedirectTimes) {
                String location = res.getHeader(HttpHeaders.NAME_LOCATION);
                if (location == null) {
                    throw new RequestsException("Redirect location not found");
                }

                Function.Method method = function.getMethod();
                if (statusCode == StatusCodes.MOVED_PERMANENTLY || statusCode == StatusCodes.FOUND || statusCode == StatusCodes.SEE_OTHER) {
                    method = Function.Method.GET;
                }

                // The redirect response itself is discarded - close it so its connection is released
                // (previously each hop leaked one).
                res.close();
                builder = function.getApi().getRequestBuilder(location, method);
                function.applyTimeouts(builder);
                if (statusCode == StatusCodes.MOVED_PERMANENTLY || statusCode == StatusCodes.FOUND || statusCode == StatusCodes.SEE_OTHER) {
                    body = null;
                } else {
                    body = function.getBody().build(builder, store);
                }
                builder.followRedirect(false);

                logger.debug(function.getApi().getName() + " redirect [method=" + method.toString() + ", url=" + location + ", body=" + body + "]");

                res = sendWithRetry(builder);
                statusCode = res.statusCode();
                if (!isRedirect(statusCode)) {
                    found = true;
                    break;
                }
            }

            if (!found) {
                throw new TooManyRedirectsException(maxRedirectTimes);
            }
        }

        long callEndTime = System.currentTimeMillis();

        boolean success = statusCode >= 200 && statusCode <= 299;
        boolean error = statusCode >= 400;

        if (error && function.getAllowedErrorCodes().contains(statusCode)) {
            success = true;
            error = false;
        }

        String response = null;

        if (function.getResponseType().equals(Function.ResponseType.BYTES)) {
            response = Base64.encodeBase64String(res.readToBytes());
            logger.debug("Base64 encoding response");
        } else {
            response = res.readToText();
        }

        String contentType = null;
        try {
            contentType = res.getHeader("Content-Type");
        } catch (Throwable ex) {
            contentType = function.getResponseType().getContentType();
        }

        if (logger.isDebugEnabled()) {
            logger.debug(function.getApi().getName() + " response [statusCode=" + statusCode + ", contentType=" + contentType + ", response=" + response + "]");
        }

        function.updateStatusTag("ResponseCode", statusCode);
        function.setStatus(success ? Function.FunctionStatus.SUCCESS : Function.FunctionStatus.FAILED);
        function.updateStatusTag("Response", error ? response : "");

        long processStartTime = 0;
        long processEndTime = 0;
        if (success && pagination != null) {
            response = fetchRemainingPages(pagination, url, headers, params, response);
        }

        if (success) {
            processStartTime = System.currentTimeMillis();
            response = function.getResponseFormat().format(store, response);
            recordResult(statusCode, contentType, response, true, null);
            function.getActions().handleResponse(store, statusCode, contentType, response);
            processEndTime = System.currentTimeMillis();
            // Request, every page and every action succeeded. Tags keep their old timestamp when a
            // value is unchanged, so this is how a reader knows the data is current.
            function.updateStatusTag("LastSuccess", new Date(processEndTime));
        } else {
            recordResult(statusCode, contentType, response, false, null);
        }

        long setupTime = setupEndTime - setupStartTime;
        long callTime = callEndTime - callStartTime;
        long processTime = processEndTime - processStartTime;
        function.updateStatusTag("LastExecutionSetupDuration", setupTime);
        function.updateStatusTag("LastExecutionCallDuration", callTime);
        function.updateStatusTag("LastExecutionProcessDuration", processTime);

        function.setHasExecuted();

        return statusCode;
    }

    /**
     * Fetches the pages after the first and returns one response with every page's items. Any page
     * failing fails the function, so actions never see a partial list.
     */
    private String fetchRemainingPages(Pagination pagination, String url, Map<String, Object> headers,
                                       List<net.dongliu.requests.Parameter<Object>> firstParams, String first) throws APIException {
        Pagination.Pages pages = pagination.pages();
        boolean more = pages.add(first);
        while (more) {
            int n = pages.count();
            RequestBuilder builder = function.getApi().getRequestBuilder(url, function.getMethod());
            function.applyTimeouts(builder);
            builder.headers(headers);
            builder.params(pagination.withParams(firstParams, n));
            function.getBody().build(builder, store);
            int statusCode;
            String body;
            try (RawResponse res = sendWithRetry(builder)) {
                statusCode = res.statusCode();
                body = res.readToText();
            }
            if (statusCode < 200 || statusCode > 299) {
                function.updateStatusTag("ResponseCode", statusCode);
                function.setStatus(Function.FunctionStatus.FAILED);
                throw new APIException("HTTP " + statusCode + " for page " + (n + 1) + " of " + url);
            }
            more = pages.add(body);
        }
        if (pages.truncated()) {
            logger.warn(function.getApi().getName() + ": " + url + " has more than " + pagination.maxPages()
                    + " pages; only the first " + pagination.maxPages() + " were read (raise pagination maxPages)");
        }
        logger.debug(function.getApi().getName() + ": " + pages.count() + " pages from " + url);
        return pages.merged();
    }

    private void recordResult(Integer statusCode, String contentType, String body, boolean success, String error) {
        result = new LastResult(statusCode, contentType, body, System.currentTimeMillis(),
                System.currentTimeMillis() - startTime, success, error, false);
        function.recordResult(result);
    }

    /**
     * Sends the request, retrying transient failures per the function's (or API's) httpRetry
     * settings: the configured status codes (429/502/503/504 by default, honoring Retry-After) and,
     * optionally, network errors such as connection failures and timeouts. Without httpRetry
     * configured this is a single send, as before.
     */
    private RawResponse sendWithRetry(RequestBuilder builder) {
        HttpSettings.Retry retry = function.getEffectiveHttpRetry();
        int attempt = 0;
        while (true) {
            RawResponse res;
            try {
                res = builder.send();
            } catch (RuntimeException ex) {
                if (retry == null || !retry.networkErrors() || attempt >= retry.max() || !isNetworkError(ex)) {
                    throw ex;
                }
                attempt++;
                long delay = retry.delayMs(attempt, null);
                logger.warn(function.getApi().getName() + ": request failed (" + ex.getMessage() + "), retry " + attempt + " of " + retry.max() + " in " + delay + "ms");
                sleep(delay, ex);
                continue;
            }

            if (retry == null || attempt >= retry.max() || !retry.retriesStatus(res.statusCode())) {
                return res;
            }
            attempt++;
            String retryAfter = null;
            try {
                retryAfter = res.getHeader("Retry-After");
            } catch (Throwable ignored) {
                // No header.
            }
            long delay = retry.delayMs(attempt, retryAfter);
            logger.warn(function.getApi().getName() + ": HTTP " + res.statusCode() + ", retry " + attempt + " of " + retry.max() + " in " + delay + "ms");
            res.close();
            sleep(delay, null);
        }
    }

    private static boolean isNetworkError(RuntimeException ex) {
        if (ex instanceof TooManyRedirectsException) {
            return false;
        }
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof java.io.IOException) {
                return true;
            }
        }
        return false;
    }

    private static void sleep(long delayMs, RuntimeException toRethrowIfInterrupted) {
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            if (toRethrowIfInterrupted != null) {
                throw toRethrowIfInterrupted;
            }
            throw new RequestsException("Interrupted while waiting to retry", ie);
        }
    }

    private static boolean isRedirect(int status) {
        return status == StatusCodes.MULTIPLE_CHOICES || status == StatusCodes.MOVED_PERMANENTLY || status == StatusCodes.FOUND || status == StatusCodes.SEE_OTHER
                || status == StatusCodes.TEMPORARY_REDIRECT || status == StatusCodes.PERMANENT_REDIRECT;
    }

    private Integer execute() {
        Integer ret = null;

        // Switched off by its `enabled` setting: no request, and the status tags are left as they are.
        if (!function.isEnabled(store)) {
            skipped = true;
            logger.debug("Not enabled, skipped");
            return null;
        }

        try {
            long functionStartTime = System.currentTimeMillis();
            startTime = functionStartTime;
            API api = function.getApi();

            function.updateStatusTag("LastExecution", new Date());
            function.updateStatusTag("State", Function.State.RUNNING.getDisplay());

            try {
                if (!api.getAuthType().isAuthenticated()) {
                    api.getAuthType().authenticate(store);
                }

                // Handle an unauthorized response: discard the rejected credentials, log in again,
                // and retry once. The generation recorded before sending lets reauthenticate() skip
                // the login if another function already re-authenticated in the meantime.
                long authGeneration = api.getAuthType().getGeneration();
                ret = _execute();
                if (ret == 401 && api.getAuthType().reauthenticate(store, authGeneration)) {
                    ret = _execute();
                }
            } catch (Throwable ex) {
                logger.error("Error with request: " + ex.getMessage(), ex);
                function.setStatus(Function.FunctionStatus.FAILED);
                function.updateStatusTag("Response", ex.toString());
                if (result == null || result.success()) {
                    // No response at all (network error, auth failure...), or a failure after a
                    // successful response (e.g. in an action) - record what went wrong.
                    recordResult(result != null ? result.statusCode() : null, result != null ? result.contentType() : null,
                            result != null ? result.body() : null, false, ex.toString());
                }
            }

            function.updateStatusTag("State", Function.State.PENDING.getDisplay());
            function.updateStatusTag("NextExecution", function.getNextExecution());

            long functionEndTime = System.currentTimeMillis();
            long functionTotalTime = functionEndTime - functionStartTime;
            function.updateStatusTag("LastExecutionDuration", functionTotalTime);
        } catch (Throwable ex) {
            logger.error("Error executing function: " + ex.getMessage(), ex);
        }

        return ret;
    }

    /** Runs on the calling thread and returns this execution's result (never null). */
    public LastResult executeForResult() {
        execute();
        return result != null ? result : new LastResult(null, null, null, System.currentTimeMillis(), 0, false, skipped ? "Function is not enabled" : "Function did not execute", false);
    }

    @Override
    public void run() {
        execute();
    }

    @Override
    public Integer call() {
        return execute();
    }
}
