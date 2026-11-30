package com.kyvislabs.api.client.common.scripting;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.inductiveautomation.ignition.common.BundleUtil;
import com.inductiveautomation.ignition.common.script.hints.JythonElement;
import com.inductiveautomation.ignition.common.script.hints.ScriptArg;
import com.kyvislabs.api.client.common.exceptions.APIException;
import org.python.core.Py;
import org.python.core.PyDictionary;
import org.python.core.PyList;
import org.python.core.PyObject;

import java.math.BigDecimal;
import java.util.Date;
import java.util.Map;

/**
 * The system.api script module, as seen from Jython in every scope. Subclasses supply the actual
 * operations (directly on the gateway, or over RPC from Client/Designer).
 */
public abstract class AbstractScriptFunctionsScriptModule {

    public static final String MODULE_ID = "com.kyvislabs.api.client";

    static {
        BundleUtil.get().addBundle(
                AbstractScriptFunctionsScriptModule.class.getSimpleName(),
                AbstractScriptFunctionsScriptModule.class.getClassLoader(),
                AbstractScriptFunctionsScriptModule.class.getName().replace('.', '/')
        );
    }

    @JythonElement(docBundlePrefix = "AbstractScriptFunctionsScriptModule")
    public void invokeFunction(@ScriptArg("apiName") String apiName, @ScriptArg("functionName") String functionName, @ScriptArg("functionParameters") PyDictionary functionParameters) throws APIException {
        invokeFunctionImpl(apiName, functionName, functionParameters);
    }

    protected abstract void invokeFunctionImpl(String apiName, String functionName, PyDictionary functionParameters) throws APIException;

    @JythonElement(docBundlePrefix = "AbstractScriptFunctionsScriptModule")
    public void updateTag(@ScriptArg("tagPath") String tagPath, @ScriptArg("value") Object value) throws APIException {
        updateTagImpl(tagPath, value);
    }

    protected abstract void updateTagImpl(String tagPath, Object value) throws APIException;

    @JythonElement(docBundlePrefix = "AbstractScriptFunctionsScriptModule")
    public PyObject getLastResult(@ScriptArg("apiName") String apiName, @ScriptArg("functionName") String functionName) throws APIException {
        return toResultDict(getLastResultJsonImpl(apiName, functionName));
    }

    protected abstract String getLastResultJsonImpl(String apiName, String functionName) throws APIException;

    @JythonElement(docBundlePrefix = "AbstractScriptFunctionsScriptModule")
    public PyObject invokeFunctionSync(@ScriptArg("apiName") String apiName, @ScriptArg("functionName") String functionName, @ScriptArg("functionParameters") PyDictionary functionParameters) throws APIException {
        return toResultDict(invokeFunctionSyncJsonImpl(apiName, functionName, functionParameters == null ? new PyDictionary() : functionParameters));
    }

    protected abstract String invokeFunctionSyncJsonImpl(String apiName, String functionName, PyDictionary functionParameters) throws APIException;

    /**
     * Turns a LastResult JSON object into a Python dict: statusCode, contentType, body, timestamp
     * (a Date), durationMs, success, error, truncated - plus "json", the body parsed as JSON (dicts,
     * lists and primitives) when it is valid JSON, else None.
     */
    static PyObject toResultDict(String json) {
        if (json == null) {
            return Py.None;
        }
        JsonElement root = JsonParser.parseString(json);
        if (!root.isJsonObject()) {
            return Py.None;
        }
        JsonObject obj = root.getAsJsonObject();
        PyDictionary dict = new PyDictionary();
        for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
            if (entry.getKey().equals("timestamp") && entry.getValue().isJsonPrimitive()) {
                dict.put("timestamp", new Date(entry.getValue().getAsLong()));
            } else {
                dict.put(entry.getKey(), toPy(entry.getValue()));
            }
        }
        PyObject parsedBody = Py.None;
        JsonElement body = obj.get("body");
        if (body != null && body.isJsonPrimitive()) {
            try {
                parsedBody = toPy(JsonParser.parseString(body.getAsString()));
            } catch (RuntimeException notJson) {
                parsedBody = Py.None;
            }
        }
        dict.put("json", parsedBody);
        return dict;
    }

    private static PyObject toPy(JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return Py.None;
        } else if (element.isJsonObject()) {
            PyDictionary dict = new PyDictionary();
            for (Map.Entry<String, JsonElement> e : element.getAsJsonObject().entrySet()) {
                dict.put(e.getKey(), toPy(e.getValue()));
            }
            return dict;
        } else if (element.isJsonArray()) {
            PyList list = new PyList();
            JsonArray array = element.getAsJsonArray();
            for (JsonElement e : array) {
                list.append(toPy(e));
            }
            return list;
        }
        JsonPrimitive p = element.getAsJsonPrimitive();
        if (p.isBoolean()) {
            return Py.java2py(p.getAsBoolean());
        } else if (p.isNumber()) {
            BigDecimal d = p.getAsBigDecimal();
            try {
                return Py.java2py(d.longValueExact());
            } catch (ArithmeticException notIntegral) {
                return Py.java2py(d.doubleValue());
            }
        }
        return Py.java2py(p.getAsString());
    }
}
