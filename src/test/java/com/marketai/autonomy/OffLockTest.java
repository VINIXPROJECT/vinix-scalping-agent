package com.marketai.autonomy;

import org.junit.jupiter.api.Test;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class OffLockTest {
    final Object monitor = new Object();
    final ExecutorService pool = Executors.newCachedThreadPool(r -> { var t = new Thread(r); t.setDaemon(true); return t; });

    @Test void otherThreadsCanUseTheMonitorWhileASlowCallRuns() throws Exception {
        var statusWaitedMs = new AtomicLong(-1);
        var result = new String[1];
        var scan = new Thread(() -> {
            synchronized (monitor) { result[0] = OffLock.call(monitor, pool, () -> { Thread.sleep(1500); return "answer"; }); }
        });
        scan.start();
        Thread.sleep(300); // the scan is now waiting for its slow call
        long t0 = System.nanoTime();
        synchronized (monitor) { statusWaitedMs.set((System.nanoTime() - t0) / 1_000_000); } // what status() or stop() would do
        assertTrue(statusWaitedMs.get() < 500, "status() was blocked for " + statusWaitedMs.get() + " ms");
        scan.join();
        assertEquals("answer", result[0]);
    }

    @Test void withoutTheMonitorTheCallJustRuns() {
        assertEquals(7, (int) OffLock.call(monitor, pool, () -> 7));
    }

    @Test void runtimeExceptionsComeBackAsTheSameException() {
        synchronized (monitor) {
            try {
                OffLock.call(monitor, pool, () -> { throw new IllegalArgumentException("boom"); });
                assertTrue(false, "expected an exception");
            } catch (IllegalArgumentException e) {
                assertEquals("boom", e.getMessage());
            }
        }
    }
}
