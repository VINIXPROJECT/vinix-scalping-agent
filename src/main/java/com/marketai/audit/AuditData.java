package com.marketai.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.marketai.upstox.UpstoxTokenService;
import jakarta.annotation.PreDestroy;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Function;

/**
 * Non-blocking OHLCV store for the audit. get() returns whatever is cached and, if it is stale,
 * schedules a background refresh (two workers, 60 s back-off on error), the same pattern as CandleWarmup.
 * The scan loop never waits on HTTP; the audit BLOCKs ("loading") until data arrives.
 * Loads 8 days of 1-minute candles (full OHLCV + OI) and, for underlyings and VIX, about 120 daily candles.
 */
@Service
public class AuditData {
    public record Pack(List<Ohlcv> minutes, List<Ohlcv> daily, Instant history, Instant intraday) {}

    private final WebClient client;
    private final UpstoxTokenService tokens;
    private final ThreadPoolTaskExecutor worker = new ThreadPoolTaskExecutor();
    private final Map<String, Pack> cache = Collections.synchronizedMap(new LinkedHashMap<String, Pack>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Pack> e) { return size() > 200; }
    });
    /** Its own thread, so a signal never waits behind the ordinary refreshes. */
    private final java.util.concurrent.ExecutorService urgent = java.util.concurrent.Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "audit-data-urgent"); t.setDaemon(true); return t; });
    private final Set<String> pending = ConcurrentHashMap.newKeySet();
    private final Map<String, Instant> retry = new ConcurrentHashMap<>();
    private final Map<String, String> errors = new ConcurrentHashMap<>();

    public AuditData(WebClient upstoxWebClient, UpstoxTokenService tokens) {
        this.client = upstoxWebClient;
        this.tokens = tokens;
        worker.setCorePoolSize(2);
        worker.setMaxPoolSize(2);
        worker.setQueueCapacity(200);
        worker.setThreadNamePrefix("audit-data-");
        worker.initialize();
    }

    /** Cached data (possibly stale or null). Triggers a background refresh when needed. */
    public Pack get(String key, boolean wantDaily) { return get(key, wantDaily, 45); }

    /** What is stored now, without asking Upstox for anything. */
    public Pack peek(String key) { return cache.get(key); }

    /** maxAgeSeconds: how old today's candles may be before a background refresh (the strategy uses 10 s). */
    public Pack get(String key, boolean wantDaily, int maxAgeSeconds) {
        Pack p = cache.get(key);
        Instant now = Instant.now();
        boolean stale = p == null
                || !Candles.day(p.history()).equals(Candles.day(now))
                || p.intraday().plusSeconds(Math.max(5, maxAgeSeconds)).isBefore(now)
                || (wantDaily && p.daily().isEmpty());
        if (stale && !retry.getOrDefault(key, Instant.EPOCH).isAfter(now) && pending.add(key)) {
            try { worker.execute(() -> load(key, wantDaily)); }
            catch (RejectedExecutionException e) { pending.remove(key); }
        }
        return p;
    }

    /**
     * Makes sure today's candles of this contract are here and not old, waiting a few seconds at most. For the moment of a signal: a signal comes once,
     * so "still loading, try again" would lose it. Never call it while holding a lock. False = still not there; the safety check then says no as before.
     */
    public boolean ready(String key, int maxAgeSeconds, long waitMillis) {
        if (fresh(key, maxAgeSeconds)) return true;
        if (retry.getOrDefault(key, Instant.EPOCH).isAfter(Instant.now())) return false; // the last try failed less than a minute ago
        try { urgent.submit(() -> { if (!fresh(key, maxAgeSeconds)) load(key, false); }).get(waitMillis, java.util.concurrent.TimeUnit.MILLISECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException | RejectedExecutionException e) { /* not in time: the answer below says so */ }
        return fresh(key, maxAgeSeconds);
    }
    private boolean fresh(String key, int maxAgeSeconds) {
        Pack p = cache.get(key); Instant now = Instant.now();
        return p != null && Candles.day(p.history()).equals(Candles.day(now)) && !p.intraday().plusSeconds(maxAgeSeconds).isBefore(now);
    }

    public Map<String, Object> status() {
        Instant now = Instant.now();
        return Map.of("cachedInstruments", cache.size(), "loading", pending.size(),
                "backingOff", retry.values().stream().filter(t -> t.isAfter(now)).count(),
                "recentErrors", Map.copyOf(errors));
    }

    void store(String key, Pack p) { cache.put(key, p); }

    void load(String key, boolean wantDaily) {
        try {
            if (!"VALID".equals(tokens.cachedValidation())) { errors.put(key, "Not authenticated"); return; }
            Pack old = cache.get(key);
            LocalDate today = LocalDate.now(Candles.IST);
            boolean newDay = old == null || !Candles.day(old.history()).equals(today);
            var minutes = new TreeMap<Instant, Ohlcv>();
            if (old != null) for (Ohlcv b : old.minutes()) minutes.put(b.time(), b);
            List<Ohlcv> daily = old == null ? List.of() : old.daily();
            Instant history = old == null ? Instant.EPOCH : old.history();
            Instant cutoff = Instant.now().minusSeconds(60); // drop the still-forming candle
            if (newDay) {
                for (Ohlcv b : parse(fetch(u -> u.pathSegment("v3", "historical-candle", key, "minutes", "1",
                        today.toString(), today.minusDays(8).toString()).build()))) if (!b.time().isAfter(cutoff)) minutes.put(b.time(), b);
                history = Instant.now();
            }
            if (wantDaily && (newDay || daily.isEmpty())) {
                var d = new TreeMap<Instant, Ohlcv>();
                for (Ohlcv b : parse(fetch(u -> u.pathSegment("v3", "historical-candle", key, "days", "1",
                        today.toString(), today.minusDays(120).toString()).build()))) d.put(b.time(), b);
                daily = List.copyOf(d.values());
            }
            for (Ohlcv b : parse(fetch(u -> u.pathSegment("v3", "historical-candle", "intraday", key, "minutes", "1").build())))
                if (!b.time().isAfter(cutoff)) minutes.put(b.time(), b);
            Instant keepFrom = Instant.now().minus(Duration.ofDays(9));
            var kept = minutes.values().stream().filter(b -> !b.time().isBefore(keepFrom)).toList();
            cache.put(key, new Pack(kept, daily, history, Instant.now()));
            retry.remove(key);
            errors.remove(key);
        } catch (Exception e) {
            retry.put(key, Instant.now().plusSeconds(60));
            errors.put(key, String.valueOf(e.getMessage()));
        } finally {
            pending.remove(key);
        }
    }

    private JsonNode fetch(Function<org.springframework.web.util.UriBuilder, URI> uri) {
        return client.get().uri(uri).headers(h -> h.setBearerAuth(tokens.requireToken()))
                .retrieve().bodyToMono(JsonNode.class).block(Duration.ofSeconds(20));
    }

    /** Candles of any size straight from Upstox (unit "minutes" or "days"). Waits for the answer: only for background jobs. */
    public List<Ohlcv> candles(String key, String unit, int size, LocalDate from, LocalDate to) {
        if (!"VALID".equals(tokens.cachedValidation())) throw new IllegalStateException("Not authenticated");
        var out = new TreeMap<Instant, Ohlcv>(); for (Ohlcv b : parse(fetch(u -> u.pathSegment("v3", "historical-candle", key, unit, String.valueOf(size), to.toString(), from.toString()).build()))) out.put(b.time(), b);
        return List.copyOf(out.values());
    }

    /** Upstox candle rows: [timestamp, open, high, low, close, volume, openInterest]. */
    public static List<Ohlcv> parse(JsonNode r) {
        if (r == null || !"success".equals(r.path("status").asText()) || !r.path("data").path("candles").isArray())
            throw new IllegalStateException("Invalid candle response");
        var out = new ArrayList<Ohlcv>();
        for (JsonNode row : r.path("data").path("candles")) {
            if (!row.isArray() || row.size() < 5) continue;
            Instant t = OffsetDateTime.parse(row.get(0).asText()).toInstant();
            double o = row.get(1).asDouble(), h = row.get(2).asDouble(), l = row.get(3).asDouble(), c = row.get(4).asDouble();
            double v = row.size() > 5 ? row.get(5).asDouble() : 0, oi = row.size() > 6 ? row.get(6).asDouble() : 0;
            if (Double.isFinite(c) && c > 0 && Double.isFinite(h) && Double.isFinite(l) && l > 0 && h >= l)
                out.add(new Ohlcv(t, o, h, l, c, Math.max(0, v), oi));
        }
        return out;
    }

    @PreDestroy public void shutdown() { worker.shutdown(); urgent.shutdownNow(); }
}
