package com.purrandpour;

import static org.junit.jupiter.api.Assertions.*;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class DemandWorkerTest {
    @Test
    void doesNothingUntilSignalledAndStaysAsleepWhenEmpty() throws Exception {
        var calls = new AtomicInteger();
        var drained = new CountDownLatch(1);
        try (var worker = new DemandWorker("test-idle", () -> {
            calls.incrementAndGet(); drained.countDown(); return null;
        })) {
            Thread.sleep(100);
            assertEquals(0, calls.get());
            worker.wake();
            assertTrue(drained.await(2, TimeUnit.SECONDS));
            Thread.sleep(1200); // Old fixed-delay workers queried again after 1s.
            assertEquals(1, calls.get());
        }
    }

    @Test
    void schedulesPersistedDeadlineThenReturnsToSleep() throws Exception {
        var calls = new AtomicInteger();
        var finished = new CountDownLatch(1);
        try (var worker = new DemandWorker("test-due", () -> {
            if (calls.incrementAndGet() == 1) return Instant.now().plusMillis(100);
            finished.countDown(); return null;
        })) {
            worker.wake();
            assertTrue(finished.await(2, TimeUnit.SECONDS));
            Thread.sleep(100);
            assertEquals(2, calls.get());
        }
    }

    @Test
    void wakeDuringDrainIsNotLostAndDoesNotOverlap() throws Exception {
        var calls = new AtomicInteger();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var finished = new CountDownLatch(1);
        try (var worker = new DemandWorker("test-race", () -> {
            if (calls.incrementAndGet() == 1) {
                entered.countDown();
                try { assertTrue(release.await(2, TimeUnit.SECONDS)); }
                catch (InterruptedException e) { throw new RuntimeException(e); }
            } else finished.countDown();
            return null;
        })) {
            worker.wake();
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            for (int i = 0; i < 100; i++) worker.wake();
            assertEquals(1, calls.get());
            release.countDown();
            assertTrue(finished.await(2, TimeUnit.SECONDS));
            Thread.sleep(100);
            assertEquals(2, calls.get());
        }
    }

    @Test
    void newWorkPreemptsAFutureDeadline() throws Exception {
        var first = new CountDownLatch(1);
        var second = new CountDownLatch(1);
        var calls = new AtomicInteger();
        try (var worker = new DemandWorker("test-preempt", () -> {
            if (calls.incrementAndGet() == 1) { first.countDown(); return Instant.now().plusSeconds(60); }
            second.countDown(); return null;
        })) {
            worker.wake();
            assertTrue(first.await(2, TimeUnit.SECONDS));
            worker.wake();
            assertTrue(second.await(2, TimeUnit.SECONDS));
        }
    }

    @Test
    void failureBacksOffInsteadOfSpinningOrDroppingWork() throws Exception {
        var calls = new AtomicInteger();
        var failed = new CountDownLatch(1);
        try (var worker = new DemandWorker("test-retry", () -> {
            calls.incrementAndGet(); failed.countDown(); throw new IllegalStateException("test outage");
        })) {
            worker.wake();
            assertTrue(failed.await(2, TimeUnit.SECONDS));
            Thread.sleep(200);
            assertEquals(1, calls.get());
        }
    }

    @Test
    void postponedFailureActuallyRetriesAndRecovers() throws Exception {
        var calls = new AtomicInteger();
        var recovered = new CountDownLatch(1);
        try (var worker = new DemandWorker("test-recovery", () -> {
            if (calls.incrementAndGet() == 1) throw new IllegalStateException("temporary outage");
            recovered.countDown(); return null;
        })) {
            worker.wake();
            assertTrue(recovered.await(8, TimeUnit.SECONDS));
            Thread.sleep(100);
            assertEquals(2, calls.get());
        }
    }

    @Test
    void closedWorkerCannotBeRestarted() throws Exception {
        var calls = new AtomicInteger();
        var worker = new DemandWorker("test-close", () -> { calls.incrementAndGet(); return null; });
        worker.close();
        worker.wake();
        Thread.sleep(100);
        assertEquals(0, calls.get());
    }
}
