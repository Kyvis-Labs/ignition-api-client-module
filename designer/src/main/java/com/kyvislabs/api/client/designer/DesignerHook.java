package com.kyvislabs.api.client.designer;

import com.inductiveautomation.ignition.client.gateway_interface.GatewayConnection;
import com.inductiveautomation.ignition.common.script.ScriptManager;
import com.inductiveautomation.ignition.common.script.hints.PropertiesFileDocProvider;
import com.inductiveautomation.ignition.designer.model.AbstractDesignerModuleHook;
import com.kyvislabs.api.client.common.scripting.ClientAPIsScriptModule;
import com.kyvislabs.api.client.common.scripting.ScriptFunctionsScriptModulePyWrapper;
import com.kyvislabs.api.client.common.scripting.interfaces.APIsInterface;

public class DesignerHook extends AbstractDesignerModuleHook {

    @Override
    public void initializeScriptManager(ScriptManager manager) {
        super.initializeScriptManager(manager);

        // Must be the same serializer the gateway registers for this interface - DEFAULT_INSTANCE
        // can't encode invokeFunction's PyDictionary argument.
        APIsInterface rpc = GatewayConnection.getRpcInterface(
                ClientAPIsScriptModule.SERIALIZER,
                "com.kyvislabs.api.client",
                APIsInterface.class
        );

        manager.addScriptModule(
                "system.api",
                new ScriptFunctionsScriptModulePyWrapper(new ClientAPIsScriptModule(rpc)),
                new PropertiesFileDocProvider()
        );
    }
}
