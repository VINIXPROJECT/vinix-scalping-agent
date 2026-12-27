package com.marketai.ai;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AiHttpTest {
    /** Same simple name as reactor.netty.http.client.PrematureCloseException, which is how the real one is recognised. */
    static class PrematureCloseException extends RuntimeException {
        PrematureCloseException() { super("Connection prematurely closed BEFORE response"); }
    }

    @Test void aDroppedConnectionIsTriedAgainAndThenSucceeds() {
        var calls = new AtomicInteger();
        String out = AiHttp.withRetry(() -> {
            if (calls.incrementAndGet() < 3) throw new PrematureCloseException();
            return "ok";
        }, 1);
        assertEquals("ok", out);
        assertEquals(3, calls.get());
    }

    @Test void itGivesUpAfterThreeAttempts() {
        var calls = new AtomicInteger();
        assertThrows(PrematureCloseException.class, () -> AiHttp.withRetry(() -> { calls.incrementAndGet(); throw new PrematureCloseException(); }, 1), "dropped every time");
        assertEquals(AiHttp.ATTEMPTS, calls.get());
    }

    @Test void otherFailuresAreNotRepeated() {
        var calls = new AtomicInteger();
        assertThrows(IllegalStateException.class, () -> AiHttp.withRetry(() -> { calls.incrementAndGet(); throw new IllegalStateException("HTTP 401"); }, 1), "a rejected key is not retried");
        assertEquals(1, calls.get());
    }

    @Test void wrappedIoErrorsCountAsDroppedConnections() {
        assertTrue(AiHttp.connectionDropped(new RuntimeException("request failed", new UncheckedIOException(new IOException("reset")))));
        assertTrue(AiHttp.connectionDropped(new RuntimeException("wrapped", new PrematureCloseException())));
        assertFalse(AiHttp.connectionDropped(new IllegalArgumentException("bad")));
        assertFalse(AiHttp.connectionDropped(null));
    }
}
