package com.kyvislabs.api.client.gateway.api.webhooks;

import com.kyvislabs.api.client.common.scripting.AbstractScriptFunctionsScriptModule;
import com.kyvislabs.api.client.gateway.GatewayHook;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reads/writes webhook keys straight to a JSON file per webhook, deliberately outside
 * ConfigurationManager - webhook keys are runtime state tracked against an external system, not
 * config, and persisting one shouldn't force the owning API to reload (it's typically already
 * running, mid-execution more often than not). Same pattern StoreFileAction uses for saved files.
 *
 * Shared between Webhook (the normal runtime read/write path) and APIMigrationStrategy (which seeds
 * this store directly during an 8.1->8.3 migration).
 */
public class WebhookKeyStore {
    /**
     * @param ttlDays the TTL (in days) the key was created with, so it can be renewed for the same
     *                period after each successful check. Null for keys persisted before this field
     *                existed (Gson leaves missing fields null) - those fall back to the webhook's ttl.
     */
    public record PersistedWebhookKey(String key, String id, Long ttl, Integer ttlDays) {
        public PersistedWebhookKey(String key, String id, Long ttl) {
            this(key, id, ttl, null);
        }
    }

    // One lock per file, shared across Webhook instances - during a reload the outgoing and incoming
    // instances of the same webhook can both write, and a per-instance lock didn't serialize them.
    private static final Map<String, Object> LOCKS = new ConcurrentHashMap<>();

    private static File getDir(File dataDir, String apiName) {
        File moduleDir = new File(dataDir, "modules/" + AbstractScriptFunctionsScriptModule.MODULE_ID);
        File apiDir = new File(moduleDir, apiName);
        return new File(apiDir, "webhooks");
    }

    public static File getFile(File dataDir, String apiName, String webhookName) {
        return new File(getDir(dataDir, apiName), webhookName + ".json");
    }

    private static Object lockFor(File file) {
        return LOCKS.computeIfAbsent(file.getAbsolutePath(), k -> new Object());
    }

    public static List<PersistedWebhookKey> read(File dataDir, String apiName, String webhookName) throws Exception {
        File file = getFile(dataDir, apiName, webhookName);
        synchronized (lockFor(file)) {
            if (!file.exists()) {
                return Collections.emptyList();
            }
            PersistedWebhookKey[] entries = GatewayHook.GSON.fromJson(Files.readString(file.toPath()), PersistedWebhookKey[].class);
            return entries != null ? List.of(entries) : Collections.emptyList();
        }
    }

    /**
     * Writes to a temp file and atomically moves it into place, so a crash mid-write can't leave a
     * truncated file behind (which previously failed to parse on the next start, silently losing
     * every key for this webhook).
     */
    public static void write(File dataDir, String apiName, String webhookName, List<PersistedWebhookKey> entries) throws Exception {
        File file = getFile(dataDir, apiName, webhookName);
        synchronized (lockFor(file)) {
            file.getParentFile().mkdirs();
            Path target = file.toPath();
            Path tmp = Files.createTempFile(target.getParent(), webhookName, ".tmp");
            try {
                Files.writeString(tmp, GatewayHook.GSON.toJson(entries), StandardCharsets.UTF_8);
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
