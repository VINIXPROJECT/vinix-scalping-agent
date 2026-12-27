package com.marketai.ai;

import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;
import reactor.netty.resources.ConnectionProvider;

import java.io.IOException;
import java.time.Duration;
import java.util.function.Supplier;

/**
 * HTTP plumbing for the AI providers. A pooled connection that sat idle can be closed by the provider, a router, a VPN or an
 * antivirus without the app noticing; the next request then fails with "Connection prematurely closed BEFORE response".
 * So idle connections are dropped early, and that kind of failure (nothing was received, nothing was changed) is tried again.
 */
final class AiHttp {
    static final int ATTEMPTS = 3;

    private AiHttp() { }

    static WebClient client(String baseUrl) {
        var pool = ConnectionProvider.builder("ai")
                .maxIdleTime(Duration.ofSeconds(15))
                .maxLifeTime(Duration.ofMinutes(4))
                .evictInBackground(Duration.ofSeconds(20))
                .build();
        return WebClient.builder().baseUrl(baseUrl)
                .clientConnector(new ReactorClientHttpConnector(HttpClient.create(pool))).build();
    }

    /** True for a dropped or reset connection, looking through wrapped causes. HTTP errors (401, 429, 400) are not connection drops. */
    static boolean connectionDropped(Throwable t) {
        for (int depth = 0; t != null && depth < 8; depth++, t = t.getCause()) {
            if (t.getClass().getName().contains("PrematureClose")) return true;
            if (t instanceof IOException) return true;
        }
        return false;
    }

    /** Runs the call, trying again (after a short wait) when the connection was dropped. Other failures are thrown at once. */
    static <T> T withRetry(Supplier<T> call, long waitMillis) {
        RuntimeException last = null;
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            try {
                return call.get();
            } catch (RuntimeException e) {
                if (!connectionDropped(e) || attempt == ATTEMPTS) throw e;
                last = e;
                try { Thread.sleep(waitMillis * attempt); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); throw e; }
            }
        }
        throw last; // not reached
    }
}
