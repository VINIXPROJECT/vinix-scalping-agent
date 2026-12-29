package com.marketai.commodity;

import com.marketai.audit.Ohlcv;
import com.marketai.config.UpstoxProperties;
import com.marketai.domain.MarketTick;
import com.marketai.flow.*;
import com.marketai.market.*;
import com.marketai.upstox.*;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The live line to Upstox for the four commodity futures: prices, volume, waiting orders and open interest, many times a second. It is a line of its own, so the index options feed is not touched, and
 * it opens itself again after a break. When it is down, strategies without order flow go on with the normal price calls.
 */
@Service
public class CommodityFeed {
    /** The part of the Upstox line that is used here; a test puts its own in place. */
    interface Line { void open(List<String> keys); boolean up(); void close(); void change(List<String> add, List<String> remove); }
    record Book(double buyers, double sellers, double average, Instant at) { }
    static final int SILENT = 120;

    private final Line line; private final Clock clock; private final FlowTracker flow = FlowTracker.wide(); private final Map<String, MarketTick> latest = new ConcurrentHashMap<>(); private final Map<String, Book> books = new ConcurrentHashMap<>(); private final Map<String, ArrayDeque<double[]>> oi = new ConcurrentHashMap<>();
    private Set<String> wanted = Set.of(), has = Set.of(); private Instant tried = Instant.EPOCH; private int failures; private volatile int reconnects; private volatile Instant heard, since; private volatile String note = "Not started"; private boolean wasUp;

    @Autowired public CommodityFeed(WebClient upstoxWebClient, UpstoxProperties properties, UpstoxTokenService tokens) { this(null, Clock.systemUTC(), upstoxWebClient, properties, tokens); }
    CommodityFeed(Line line, Clock clock) { this(line, clock, null, null, null); }
    private CommodityFeed(Line line, Clock clock, WebClient web, UpstoxProperties p, UpstoxTokenService tokens) {
        this.clock = clock; if (line != null) { this.line = line; return; } var socket = new UpstoxWebSocketClient(web, p, new MarketTickHandler() { // not a bean of its own: the index feed must keep finding exactly one handler
            public void onTick(MarketTick t) { CommodityFeed.this.onTick(t); } public void onBook(String key, double average, double buyers, double sellers, double previousClose) { CommodityFeed.this.onBook(key, average, buyers, sellers, previousClose); }
        }, tokens);
        this.line = new Line() { public void open(List<String> keys) { socket.disconnect(); socket.connectAndSubscribe(keys); } public boolean up() { return socket.isConnected(); } public void close() { socket.disconnect(); } public void change(List<String> a, List<String> r) { socket.updateSubscriptions(a, r); } };
    }
    void onTick(MarketTick t) {
        heard = t.receivedTime(); latest.merge(t.instrumentKey(), t, (a, b) -> b.receivedTime().isBefore(a.receivedTime()) ? a : b); flow.onTick(t); if (t.openInterest() <= 0) return; var q = oi.computeIfAbsent(t.instrumentKey(), x -> new ArrayDeque<>());
        synchronized (q) { long s = t.receivedTime().getEpochSecond(); if (q.isEmpty() || s - q.peekLast()[0] >= 15) { q.addLast(new double[]{s, t.openInterest(), t.ltp().doubleValue()}); while (q.size() > 260) q.removeFirst(); } }
    }
    void onBook(String key, double average, double buyers, double sellers, double previousClose) { books.put(key, new Book(buyers, sellers, average, clock.instant())); }

    /** Called every few seconds. trading = the exchange is open and the user is logged in. Returns DOWN or BACK once when that changes, else null. */
    synchronized String keep(Collection<String> keys, boolean trading) {
        var now = clock.instant(); wanted = Set.copyOf(keys); if (!trading || wanted.isEmpty()) { if (line.up()) line.close(); has = Set.of(); failures = 0; wasUp = false; note = trading ? "No contracts yet" : "Off until the exchange opens"; return null; }
        boolean silent = line.up() && heard != null && since != null && Duration.between(heard.isAfter(since) ? heard : since, now).getSeconds() > SILENT;
        if (line.up() && !silent) {
            if (!has.equals(wanted)) try { var add = wanted.stream().filter(x -> !has.contains(x)).toList(); var gone = has.stream().filter(x -> !wanted.contains(x)).toList(); if (!has.isEmpty()) line.change(add, gone); has = wanted; } catch (RuntimeException e) { line.close(); return null; }
            failures = 0; note = "Connected"; if (!wasUp) { wasUp = true; if (reconnects++ > 0) return "BACK"; } return null;
        }
        String said = wasUp ? "DOWN" : null; wasUp = false; if (silent) { line.close(); note = "No prices for two minutes; connecting again"; } int wait = Math.min(120, 10 << Math.min(4, failures)); if (Duration.between(tried, now).getSeconds() < wait) return said;
        tried = now; failures++; try { line.open(List.copyOf(wanted)); has = wanted; since = now; note = "Connecting"; } catch (RuntimeException e) { has = Set.of(); note = "Could not connect; trying again in " + Math.min(120, 10 << Math.min(4, failures)) + " seconds"; } return said;
    }
    public boolean up() { return line.up(); }
    public Map<String, Object> status() { var now = clock.instant(); var h = heard; return CommodityDesk.mapOf("connected", line.up(), "note", note, "lastPriceSeconds", h == null ? null : Math.max(0, Duration.between(h, now).getSeconds()), "reconnects", Math.max(0, reconnects - 1), "contracts", has.size()); }
    MarketTick tick(String key) { return latest.get(key); }
    /** Open interest now against some minutes ago, in percent, or null. */
    Double oiChange(String key, int minutes) { var q = oi.get(key); if (q == null) return null; synchronized (q) { if (q.isEmpty()) return null; double[] n = q.peekLast(), a = null; for (var x : q) if (n[0] - x[0] <= minutes * 60 + 30 && n[0] - x[0] >= minutes * 60 - 30) { a = x; break; } return a == null || !(a[1] > 0) ? null : (n[1] / a[1] - 1) * 100; } }

    /** bars = today's finished 5-minute candles, for the zones. Null without a live line. */
    FlowView view(String key, List<Ohlcv> bars, double atr, Double vwap) {
        var now = clock.instant(); if (!flow.fresh(key, now, 90)) return null; var st = flow.stats(key, now); if (st == null) return null; var d = new LinkedHashMap<String, Double>(); for (int w : FlowView.WINDOWS) d.put(FlowView.name(w), st.usable() ? flow.recentSeconds(key, w == 900 ? 899 : w, now) : null);
        var b = books.get(key); Double book = b == null || b.at.plusSeconds(180).isBefore(now) || !(b.buyers + b.sellers > 0) ? null : (b.buyers - b.sellers) / (b.buyers + b.sellers); String div = null, zone = null, soak = null; Double far = null; int n = bars.size(); double price = n == 0 ? 0 : bars.get(n - 1).close();
        if (n >= 4 && atr > 0) {
            double move = (price - bars.get(n - 4).close()) / atr; Double f = d.get("15m"); if (f != null && Math.abs(f) >= 0.15 && Math.abs(move) >= 0.5 && Math.signum(f) != Math.signum(move)) div = f > 0 ? "BULLISH" : "BEARISH";
            var last = bars.get(n - 1); Double g = d.get("5m"); double sum = 0; for (int i = Math.max(0, n - 21); i < n - 1; i++) sum += bars.get(i).volume(); double avg = n > 1 ? sum / Math.min(20, n - 1) : 0; if (g != null && Math.abs(g) >= 0.25 && last.volume() >= 1.5 * avg && Math.abs(last.close() - last.open()) <= 0.25 * atr) soak = g < 0 ? "BUYERS" : "SELLERS"; // a lot was sold and price did not fall: buyers took it
            var zones = Zones.find(bars, price, vwap, 600); if (!zones.isEmpty()) { var z = zones.get(0); if (z.distance(price) <= 2 * atr) { zone = z.buy() ? "BUY" : "SELL"; far = z.distance(price) / atr; } }
        }
        var q = flow.quality(key, now); return new FlowView(d, book, st.known(), div, zone, far, soak, now, q.ready(), q.classified());
    }
    @PreDestroy public void stop() { line.close(); }
}
