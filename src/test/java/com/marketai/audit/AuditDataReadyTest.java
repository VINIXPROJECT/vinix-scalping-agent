package com.marketai.audit;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** A signal comes once: the option's candles must be there when the safety check looks, not one scan later. */
class AuditDataReadyTest {
    static final class Slow extends AuditData {
        final AtomicInteger loads = new AtomicInteger(); final long millis; final boolean works;
        Slow(long millis, boolean works) { super(null, null); this.millis = millis; this.works = works; }
        @Override void load(String key, boolean wantDaily) {
            loads.incrementAndGet(); try { Thread.sleep(millis); } catch (InterruptedException e) { return; }
            if (works) store(key, new Pack(List.of(), List.of(), Instant.now(), Instant.now()));
        }
    }
    @Test void waitsForAFirstLoad() {
        var d = new Slow(150, true); assertNull(d.peek("A")); assertTrue(d.ready("A", 60, 4000)); assertNotNull(d.peek("A")); assertEquals(1, d.loads.get());
        assertTrue(d.ready("A", 60, 4000)); assertEquals(1, d.loads.get(), "already there: nothing is fetched again"); d.shutdown();
    }
    @Test void refreshesOldCandles() {
        var d = new Slow(10, true); d.store("A", new AuditData.Pack(List.of(), List.of(), Instant.now(), Instant.now().minusSeconds(1100))); assertTrue(d.ready("A", 60, 4000)); assertEquals(1, d.loads.get());
        assertTrue(d.peek("A").intraday().isAfter(Instant.now().minusSeconds(30))); d.shutdown();
    }
    @Test void neverWaitsForLong() {
        var d = new Slow(3000, true); long t = System.nanoTime(); assertFalse(d.ready("A", 60, 200)); assertTrue(System.nanoTime() - t < 1_500_000_000L); d.shutdown();
        var broken = new Slow(5, false); assertFalse(broken.ready("A", 60, 1000), "no data stays no data"); broken.shutdown();
    }
}
