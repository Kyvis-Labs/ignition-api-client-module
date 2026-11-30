package com.kyvislabs.api.client.gateway.api.webhooks;

import com.inductiveautomation.ignition.common.model.values.QualityCode;
import com.inductiveautomation.ignition.common.sqltags.model.types.DataType;
import com.inductiveautomation.ignition.common.tags.model.TagPath;
import com.inductiveautomation.ignition.gateway.tags.managed.WriteHandler;
import com.kyvislabs.api.client.common.exceptions.APIException;
import com.kyvislabs.api.client.gateway.api.functions.Function;
import com.kyvislabs.api.client.gateway.api.interfaces.VariableStore;

import java.util.Date;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

public class WebhookKey implements VariableStore, WriteHandler {
    private Webhook webhook;
    private String key;
    private String id;
    private String url;
    private Date ttl;
    private ScheduledFuture ttlFuture;
    private Date lastCheck;
    private boolean exists;
    // TTL period (days) this key was created with, used to renew `ttl` after each successful
    // check/add. Null if unknown (keys persisted by older versions) - falls back to the webhook's.
    private Integer ttlDays;
    private volatile boolean removed = false;
    private int failedAttempts = 0;

    private static final long RETRY_INITIAL_MS = TimeUnit.MINUTES.toMillis(1);
    private static final long RETRY_MAX_MS = TimeUnit.HOURS.toMillis(1);

    public WebhookKey(Webhook webhook, String key, String id, String url, Date ttl, Integer ttlDays) {
        this.webhook = webhook;
        this.key = key;
        this.id = id;
        this.url = url;
        this.ttl = ttl;
        this.ttlDays = ttlDays;
        this.lastCheck = null;
        this.exists = false;

        if (key != null) {
            initTags();
            updateTags();
        }
    }

    public synchronized String getKey() {
        return key;
    }

    public synchronized String getId() {
        return id;
    }

    public synchronized void setId(String id) {
        this.id = id;
        webhook.persistWebhookKeys();
    }

    public synchronized String getUrl() {
        return url;
    }

    public synchronized Date getTtl() {
        return ttl;
    }

    public synchronized Integer getTtlDays() {
        return ttlDays;
    }

    private synchronized Integer effectiveTtlDays() {
        return ttlDays != null ? ttlDays : webhook.getDefaultTTL();
    }

    /**
     * Pushes the TTL out by another period after the external registration was (re)confirmed.
     * Previously the TTL was fixed at creation, so once it passed, getTTLMs() returned null and the
     * periodic recheck silently stopped for good after its first run.
     */
    private void renewTtl() {
        Integer days = effectiveTtlDays();
        if (days == null) {
            return;
        }
        synchronized (this) {
            this.ttl = webhook.getWebhookTTLDate(days);
        }
        webhook.persistWebhookKeys();
    }

    public void cancelTimer() {
        ScheduledFuture future = getTtlFuture();
        if (future != null) {
            // false, not true: this can be reached from inside the timer's own running task
            // (check/add -> needsAuth() -> pause() -> shutdown -> here). See Schedule.shutdown().
            future.cancel(false);
        }
    }

    private boolean isActive() {
        return !removed && !webhook.isShutdown();
    }

    public synchronized ScheduledFuture getTtlFuture() {
        return ttlFuture;
    }

    public synchronized void setTtlFuture(ScheduledFuture ttlFuture) {
        this.ttlFuture = ttlFuture;
    }

    public synchronized Date getLastCheck() {
        return lastCheck;
    }

    public synchronized void setLastCheck(Date lastCheck) {
        this.lastCheck = lastCheck;
    }

    public synchronized boolean isExists() {
        return exists;
    }

    public synchronized void setExists(boolean exists) {
        this.exists = exists;
    }

    public synchronized Long getTTLMs() {
        Date ttl = getTtl();
        if (ttl != null) {
            Date current = new Date();
            long ms = ttl.getTime() - current.getTime();
            if (ms < 0) {
                return null;
            } else {
                return ms;
            }
        }

        return null;
    }

    private String getTagPrefix() {
        return String.format("%s/Webhooks/%s/%s", webhook.getApi().getName(), webhook.getName(), getKey());
    }

    private void initTags() {
        webhook.getApi().getTagManager().configureTag(String.format("%s/Id", getTagPrefix()), DataType.String);
        webhook.getApi().getTagManager().configureTag(String.format("%s/URL", getTagPrefix()), DataType.String);
        webhook.getApi().getTagManager().configureTag(String.format("%s/TTL", getTagPrefix()), DataType.DateTime);
        webhook.getApi().getTagManager().configureTag(String.format("%s/Last Check", getTagPrefix()), DataType.DateTime);
        webhook.getApi().getTagManager().configureTag(String.format("%s/Exists", getTagPrefix()), DataType.Boolean);
        webhook.getApi().getTagManager().configureTag(String.format("%s/Remove", getTagPrefix()), DataType.Boolean, false);
        webhook.getApi().getTagManager().registerWriteHandler(String.format("%s/Remove", getTagPrefix()), this);
    }

    private void updateTags() {
        updateStatusTag("Id", getId());
        updateStatusTag("URL", getUrl());
        updateStatusTag("TTL", getTtl());
        updateStatusTag("Exists", isExists());
        updateStatusTag("Last Check", getLastCheck());
    }

    private void removeTags() {
        webhook.getApi().getTagManager().removeTag(String.format("%s/Id", getTagPrefix()));
        webhook.getApi().getTagManager().removeTag(String.format("%s/URL", getTagPrefix()));
        webhook.getApi().getTagManager().removeTag(String.format("%s/TTL", getTagPrefix()));
        webhook.getApi().getTagManager().removeTag(String.format("%s/Exists", getTagPrefix()));
        webhook.getApi().getTagManager().removeTag(String.format("%s/Last Check", getTagPrefix()));
        webhook.getApi().getTagManager().removeTag(String.format("%s/Remove", getTagPrefix()));
        webhook.getApi().getTagManager().removeTag(getTagPrefix());
    }

    public void updateStatusTag(String tag, Object value) {
        webhook.getApi().getTagManager().tagUpdate(String.format("%s/%s", getTagPrefix(), tag), value);
    }

    @Override
    public String getStoreName() {
        return "webhook";
    }

    @Override
    public synchronized Object getVariable(String name) throws APIException {
        if (name.equals("key")) {
            return getKey();
        } else if (name.equals("id")) {
            return getId();
        } else if (name.equals("name")) {
            return webhook.getName();
        } else if (name.equals("url")) {
            return getUrl();
        }

        throw new APIException("Variable '" + name + "' doesn't exist");
    }

    @Override
    public void setVariable(String name, Object value) {
        // no-op
    }

    // Only ever called for checkOnStart webhooks - see Webhook.init(), which deliberately never
    // calls this (or execute(VariableStore)) for a WebhookAction-created key. Uses `this` directly
    // (store name "webhook") since checkOnStart's check/add are written expecting the WebhookKey
    // itself, e.g. Google SDM's add body uses {{var::webhook.url}}.
    public void execute() {
        execute(this);
    }

    public void execute(VariableStore store) {
        if (!isActive()) {
            return;
        }
        webhook.getApi().getGatewayContext().getScheduledExecutorService().execute(new WebhookRunnable(store));
    }

    // Uses `this` directly (store name "webhook"), same as execute() above - see there for why. A
    // WebhookAction-created key's recheck therefore doesn't see whatever custom variables (or even
    // {{var::handler.xxx}} for the fixed fields) its owning function's action originally supplied;
    // that's fine since this only fires for a key that already has a ttl configured, which is the
    // checkOnStart case check/add are written for.
    public void schedule() {
        if (!isActive()) {
            return;
        }
        if (isExists()) {
            if (getTTLMs() != null) {
                if (getTtlFuture() != null) {
                    // false, not true: schedule() is called at the end of WebhookRunnable.run()
                    // itself, so getTtlFuture() here is often that same currently-executing task -
                    // interrupting it would interrupt the calling thread itself. See
                    // Schedule.shutdown() for the full explanation of this pattern.
                    getTtlFuture().cancel(false);
                }
                setTtlFuture(webhook.getApi().getGatewayContext().getScheduledExecutorService().schedule(new WebhookRunnable(this), getTTLMs(), TimeUnit.MILLISECONDS));
            }
        }
    }

    /**
     * After a failed check/add of an automatically-managed key, try again with exponential backoff
     * (1 minute doubling up to 1 hour). Previously a failure at startup (e.g. the network not up yet)
     * left a checkOnStart webhook unregistered until the next reload or restart.
     */
    private void scheduleRetry() {
        if (!isActive()) {
            return;
        }
        long delay;
        synchronized (this) {
            delay = Math.min(RETRY_MAX_MS, RETRY_INITIAL_MS << Math.min(failedAttempts, 10));
            failedAttempts++;
        }
        webhook.getLogger().warn(getKey() + ": webhook registration failed, retrying in " + TimeUnit.MILLISECONDS.toSeconds(delay) + "s");
        cancelTimer();
        setTtlFuture(webhook.getApi().getGatewayContext().getScheduledExecutorService().schedule(new WebhookRunnable(this), delay, TimeUnit.MILLISECONDS));
    }

    public void handleResponse(int statusCode, String contentType, String response) throws APIException {
        try {
            response = webhook.getHandle().getResponseFormat().format(this, response);
            webhook.getHandle().getActions().handleResponse(this, statusCode, contentType, response);
        } catch (Throwable t) {
            webhook.getHandle().setStatus(Function.FunctionStatus.FAILED);
            webhook.getLogger().error("Error handling webhook response", t);
            throw t;
        }

        webhook.getHandle().setStatus(Function.FunctionStatus.SUCCESS);
    }

    @Override
    public QualityCode write(TagPath tagPath, Object o) {
        updateStatusTag("Remove", false);

        // Dispatched async, not run inline - webhook.getRemove().callBlocking(this) is a network
        // call, and blocking here would tie up whatever (often limited-size) thread pool the tag
        // system uses to deliver writes, the same way TagWriteHandler.write() dispatches its
        // function calls via executeAsync() instead of running them inline. The write to this tag
        // itself always succeeds; removal happens in the background.
        webhook.getApi().getGatewayContext().getScheduledExecutorService().execute(this::remove);
        return QualityCode.Good;
    }

    private void remove() {
        boolean failed = false;

        // Stop the TTL recheck first - otherwise it later found the webhook missing and re-added it
        // with the external system for a key that no longer exists locally.
        removed = true;
        cancelTimer();

        Integer statusCode = webhook.getRemove().callBlocking(this);
        if (statusCode == null || statusCode < 200 || statusCode > 299) {
            webhook.getLogger().error(getKey() + ": Error calling webhook remove function");
            failed = true;
        }

        try {
            webhook.getWebhookKeys().remove(getKey());
            webhook.persistWebhookKeys();
        } catch (Throwable ex) {
            webhook.getLogger().error(getKey() + ": Error removing webhook from map", ex);
            failed = true;
        }

        try {
            removeTags();
        } catch (Throwable ex) {
            webhook.getLogger().error(getKey() + ": Error removing webhook tags", ex);
            failed = true;
        }

        if (failed) {
            webhook.getLogger().error(getKey() + ": Error removing webhook");
        }
    }

    public class WebhookRunnable implements Runnable {
        private VariableStore store;

        public WebhookRunnable(VariableStore store) {
            this.store = store;
        }

        @Override
        public void run() {
            if (!isActive()) {
                return;
            }
            try {
                boolean exists = false;
                boolean added = false;

                Integer statusCode = webhook.getCheck().callBlocking(store);
                if (statusCode != null && statusCode >= 200 && statusCode <= 299) {
                    exists = true;
                }
                setLastCheck(new Date());

                if (!exists) {
                    statusCode = webhook.getAdd().callBlocking(store);
                    if (statusCode != null && statusCode >= 200 && statusCode <= 299) {
                        exists = true;
                    }

                    if (exists) {
                        added = true;
                        try {
                            setId((String) webhook.getAdd().getVariable("id"));
                        } catch (Throwable ex) {
                            webhook.getLogger().debug("Error getting webhook id variable", ex);
                        }
                    }
                }

                if (!isActive()) {
                    // Removed or shut down while check/add was in flight - don't re-arm anything.
                    return;
                }

                setExists(exists);
                if (exists) {
                    synchronized (WebhookKey.this) {
                        failedAttempts = 0;
                    }
                    // A fresh registration starts a new lifetime with the external system. A check that
                    // merely confirms an existing one keeps the current recheck time, unless that time
                    // has already passed (the subscription outlived it), in which case push it out so
                    // rechecks keep happening.
                    if (added || getTTLMs() == null) {
                        renewTtl();
                    }
                    schedule();
                } else if (store == WebhookKey.this) {
                    // Only automatically-managed keys (checkOnStart / TTL recheck) retry on their own;
                    // a WebhookAction-created key is re-checked by its owning function's schedule.
                    scheduleRetry();
                }
                updateTags();
            } catch (Throwable ex) {
                webhook.getLogger().error(getKey() + ": Error checking webhook", ex);
                if (store == WebhookKey.this) {
                    scheduleRetry();
                }
            }
        }
    }
}
