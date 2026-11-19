package com.purrandpour;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs only when signalled or when persisted work is due. A null next deadline
 * means completely idle, not "check again later". One thread serializes drains;
 * signals received during a drain cannot be lost.
 */
final class DemandWorker implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(DemandWorker.class);
    private final ScheduledThreadPoolExecutor executor;
    private final Supplier<Instant> drain;
    private ScheduledFuture<?> pending;
    private Instant deadline;
    private boolean running;
    private boolean signalled;
    private boolean closed;
    private int failures;
    private long generation;

    DemandWorker(String name, Supplier<Instant> drain) {
        this.drain = drain;
        executor = new ScheduledThreadPoolExecutor(1, task -> {
            Thread thread = new Thread(task, name);
            thread.setDaemon(true);
            return thread;
        });
        executor.setRemoveOnCancelPolicy(true);
    }

    synchronized void wake() {
        if (closed) return;
        if (running) {
            signalled = true;
        } else {
            schedule(Instant.now());
        }
    }

    private void schedule(Instant at) {
        if (closed || at == null) return;
        if (pending != null && deadline != null && !at.isBefore(deadline)) return;
        if (pending != null) pending.cancel(false);
        deadline = at;
        long token = ++generation;
        pending = executor.schedule(() -> run(token), Math.max(0, Duration.between(Instant.now(), at).toMillis()), TimeUnit.MILLISECONDS);
    }

    private void run(long token) {
        synchronized (this) {
            if (closed || token != generation) return;
            pending = null;
            deadline = null;
            running = true;
        }
        Instant next;
        try {
            next = drain.get();
            failures = 0;
        } catch (Exception e) {
            // Database/broker outages must not discard work or start a hot loop.
            int seconds = (int) Math.min(300, 5L << Math.min(failures++, 6));
            next = Instant.now().plusSeconds(seconds);
            log.warn("Background work postponed {} seconds after {}", seconds, e.getClass().getSimpleName());
        }
        synchronized (this) {
            running = false;
            if (signalled) {
                signalled = false;
                Instant now = Instant.now();
                if (next == null || now.isBefore(next)) next = now;
            }
            schedule(next);
        }
    }

    @Override
    public synchronized void close() {
        closed = true;
        if (pending != null) pending.cancel(false);
        executor.shutdownNow();
    }
}
