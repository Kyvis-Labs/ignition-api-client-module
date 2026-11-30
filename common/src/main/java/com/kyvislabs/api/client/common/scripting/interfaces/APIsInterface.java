package com.kyvislabs.api.client.common.scripting.interfaces;

import com.inductiveautomation.ignition.common.rpc.RpcInterface;
import com.kyvislabs.api.client.common.exceptions.APIException;
import org.python.core.PyDictionary;

/**
 * Gateway-side operations behind system.api, called directly in gateway scope and over RPC from
 * Vision Client/Designer. Results are exchanged as JSON strings (which every serializer handles)
 * and turned into Python dicts by AbstractScriptFunctionsScriptModule in the calling scope.
 */
@RpcInterface(packageId = "apis.kyvislabs")
public interface APIsInterface {
    void invokeFunction(String apiName, String functionName, PyDictionary functionParameters) throws APIException;

    void updateTag(String tagPath, Object value) throws APIException;

    /** @return the function's last result as JSON, or "null" if it hasn't run (or cached) yet. */
    String getLastResultJson(String apiName, String functionName) throws APIException;

    /** Runs the function to completion and returns that execution's result as JSON. */
    String invokeFunctionSyncJson(String apiName, String functionName, PyDictionary functionParameters) throws APIException;
}
