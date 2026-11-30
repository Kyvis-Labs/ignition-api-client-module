package com.kyvislabs.api.client.gateway.api.functions;

import com.kyvislabs.api.client.common.scripting.AbstractScriptFunctionsScriptModule;
import com.kyvislabs.api.client.gateway.GatewayHook;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Persists a function's {@link LastResult} (for functions with cacheResult: true) to
 * {@code <dataDir>/modules/com.kyvislabs.api.client/<apiName>/results/<function>.json}, written
 * atomically so a crash can't leave a half-written file.
 */
public final class ResultStore {
    private static final Map<String, Object> LOCKS = new ConcurrentHashMap<>();

    private ResultStore() {
    }

    static File getFile(File dataDir, String apiName, String functionKey) {
        File moduleDir = new File(dataDir, "modules/" + AbstractScriptFunctionsScriptModule.MODULE_ID);
        File resultsDir = new File(new File(moduleDir, apiName), "results");
        return new File(resultsDir, functionKey.replaceAll("[^A-Za-z0-9._-]", "_") + ".json");
    }

    public static LastResult read(File dataDir, String apiName, String functionKey) throws Exception {
        File file = getFile(dataDir, apiName, functionKey);
        synchronized (LOCKS.computeIfAbsent(file.getAbsolutePath(), k -> new Object())) {
            if (!file.exists()) {
                return null;
            }
            return GatewayHook.GSON.fromJson(Files.readString(file.toPath(), StandardCharsets.UTF_8), LastResult.class);
        }
    }

    public static void write(File dataDir, String apiName, String functionKey, LastResult result) throws Exception {
        File file = getFile(dataDir, apiName, functionKey);
        synchronized (LOCKS.computeIfAbsent(file.getAbsolutePath(), k -> new Object())) {
            file.getParentFile().mkdirs();
            Path target = file.toPath();
            Path tmp = Files.createTempFile(target.getParent(), "result", ".tmp");
            try {
                Files.writeString(tmp, GatewayHook.GSON.toJson(result), StandardCharsets.UTF_8);
                try {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
        }
    }
}
