package com.marketai.autonomy;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/**
 * Runs a slow call (an AI or news request) on another thread while the caller waits with {@code monitor.wait()}, which hands the monitor back
 * so that other synchronized methods on the same object (the dashboard's status, Start and Stop) are not blocked in the meantime.
 * The caller must hold the monitor; if it does not, the call is simply run on the calling thread.
 */
final class OffLock {
    private OffLock() { }

    static <T> T call(Object monitor, ExecutorService pool, Callable<T> call) {
        if (!Thread.holdsLock(monitor)) {
            try { return call.call(); }
            catch (RuntimeException e) { throw e; }
            catch (Exception e) { throw new IllegalStateException(e); }
        }
        Future<T> f = pool.submit(call);
        try {
            while (!f.isDone()) monitor.wait(50);
            return f.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            f.cancel(true);
            return null;
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException re) throw re;
            throw new IllegalStateException(e.getCause());
        }
    }
}
