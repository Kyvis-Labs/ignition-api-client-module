package com.kyvislabs.api.client.gateway.api.functions;

import java.util.Date;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public class Retry {
    private int duration;
    private TimeUnit unit;
    private int max;
    private int executionCount;
    // Every retry that's been scheduled but hasn't started yet, so shutdown() can cancel all of them
    // (previously only the most recently scheduled one was tracked, so the others outlived a reload
    // and ran against the dead API instance).
    private final Set<ScheduledFuture<?>> pending = ConcurrentHashMap.newKeySet();
    private volatile boolean shutdown = false;

    public Retry(int duration, TimeUnit unit, int max) {
        this.duration = duration;
        this.unit = unit;
        this.max = max;
        this.executionCount = 0;
    }

    public static Retry parseRetry(Function function, Map functionMap) {
        if (functionMap.containsKey("retry")) {
            Map retryMap = (Map) functionMap.get("retry");
            int duration = (int) retryMap.getOrDefault("duration", 5);
            TimeUnit unit = TimeUnit.valueOf(retryMap.getOrDefault("unit", "minutes").toString().toUpperCase());
            int max = (int) retryMap.getOrDefault("max", 5);
            return new Retry(duration, unit, max);
        }
        return null;
    }

    public synchronized int getDuration() {
        return duration;
    }

    public synchronized TimeUnit getUnit() {
        return unit;
    }

    public synchronized int getMax() {
        return max;
    }

    public synchronized int getExecutionCount() {
        return executionCount;
    }

    public synchronized void clearExecutionCount() {
        this.executionCount = 0;
    }

    /**
     * Claims one retry attempt. Returns false once {@code max} consecutive retries have been used
     * (resetting the count, so a later, independent execution starts a fresh series) or after
     * shutdown. Previously the count was never incremented, so a condition that never became true
     * retried forever.
     */
    public synchronized boolean tryAcquireAttempt() {
        if (shutdown) {
            return false;
        }
        if (executionCount >= max) {
            executionCount = 0;
            return false;
        }
        executionCount++;
        return true;
    }

    public void schedule(ScheduledExecutorService executorService, Runnable task) {
        if (shutdown) {
            return;
        }
        if (getDuration() == 0) {
            executorService.execute(() -> {
                if (!shutdown) {
                    task.run();
                }
            });
            return;
        }
        AtomicReference<ScheduledFuture<?>> self = new AtomicReference<>();
        ScheduledFuture<?> future = executorService.schedule(() -> {
            ScheduledFuture<?> me = self.get();
            if (me != null) {
                pending.remove(me);
            }
            if (!shutdown) {
                task.run();
            }
        }, getDuration(), getUnit());
        self.set(future);
        pending.add(future);
        if (shutdown) {
            // Lost a race with shutdown() - make sure this one doesn't survive it.
            future.cancel(false);
            pending.remove(future);
        }
    }

    public void shutdown() {
        shutdown = true;
        for (ScheduledFuture<?> future : pending) {
            // false, not true: shutdown can be reached from inside a retry's own running task (see
            // Schedule.shutdown()), and interrupting would interrupt the calling thread itself.
            future.cancel(false);
        }
        pending.clear();
    }

    @Override
    public String toString() {
        return String.format("%d %s", getDuration(), getUnit().toString().toLowerCase());
    }
}
