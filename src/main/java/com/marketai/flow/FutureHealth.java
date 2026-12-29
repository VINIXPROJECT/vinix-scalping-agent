package com.marketai.flow;

import com.marketai.audit.Ohlcv;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * Watches the price stream of each index future by itself. No prices can mean that nobody trades or that the subscription is gone, and only the second must be repaired. The exchange's own
 * candles, fetched on another way, tell them apart: volume in a minute after the last price means trades took place that the stream did not bring.
 */
public final class FutureHealth {
    public enum State { NO_CONTRACT, LINE_DOWN, LIVE, QUIET, UNCLEAR, LOST }
    static final int LIVE = 10, UNCLEAR = 60, ASK_UNCLEAR = 90; static final long[] PAUSE = {30, 60, 120, 300};
    private static final class One { String future; State state = State.LINE_DOWN; Instant lastTick, since, askedAt, recoveredAt, lostAt; int asked, row, recovered; boolean waiting, failed; java.time.LocalDate day; }
    private final Map<String, One> all = new LinkedHashMap<>();

    /** bars = the candles of the future as the exchange lists them. Returns true at the moment a stream turns out to be lost. */
    public synchronized boolean look(String index, String future, Instant lastTick, Instant lineSince, boolean lineAlive, List<Ohlcv> bars, Instant now) {
        var o = all.computeIfAbsent(index, k -> new One()); var day = com.marketai.audit.Candles.day(now); if (!day.equals(o.day)) { o.day = day; o.asked = o.row = o.recovered = 0; o.waiting = o.failed = false; o.askedAt = o.recoveredAt = o.lostAt = null; }
        if (future == null) { set(o, State.NO_CONTRACT, now); o.future = null; return false; } if (!future.equals(o.future)) { o.future = future; o.row = 0; o.askedAt = null; o.waiting = false; }
        o.lastTick = lastTick; if (!lineAlive) { set(o, State.LINE_DOWN, now); return false; }
        Instant from = lastTick == null || lineSince != null && lastTick.isBefore(lineSince) ? lineSince : lastTick; long gone = from == null ? 0 : Duration.between(from, now).getSeconds();
        if (lastTick != null && Duration.between(lastTick, now).getSeconds() <= LIVE) { if (o.waiting && lastTick.isAfter(o.askedAt)) { o.recovered++; o.recoveredAt = lastTick; } o.waiting = o.failed = false; o.row = 0; set(o, State.LIVE, now); return false; }
        boolean traded = from != null && gone > LIVE && bars.stream().anyMatch(b -> b.volume() > 0 && !b.time().isBefore(from)); // a whole minute that began after the last price
        boolean first = traded && o.state != State.LOST; if (first) o.lostAt = now; set(o, traded ? State.LOST : gone < UNCLEAR ? State.QUIET : State.UNCLEAR, now); return first;
    }
    private static void set(One o, State s, Instant now) { if (o.state != s || o.since == null) { o.state = s; o.since = now; } }

    /** The futures to subscribe again now: lost ones at once, unclear ones after a minute and a half, then with longer and longer pauses. */
    public synchronized List<String> toAsk(Instant now) {
        var out = new ArrayList<String>();
        for (var o : all.values()) if (o.future != null && (o.state == State.LOST || o.state == State.UNCLEAR && o.since.plusSeconds(ASK_UNCLEAR - UNCLEAR).isBefore(now)) && (o.askedAt == null || !o.askedAt.plusSeconds(PAUSE[Math.min(PAUSE.length - 1, Math.max(0, o.row - 1))]).isAfter(now))) out.add(o.future);
        return out;
    }
    public synchronized void asked(String future, boolean sent, Instant now) { for (var o : all.values()) if (future.equals(o.future)) { o.askedAt = now; o.asked++; o.row++; o.failed = !sent; o.waiting = sent; } }

    public synchronized Map<String, Object> view(String index, Instant now) {
        var o = all.get(index); var m = new LinkedHashMap<String, Object>(); if (o == null) return m;
        m.put("state", o.state.name()); m.put("since", str(o.since)); m.put("lastTick", str(o.lastTick)); m.put("asked", o.asked); m.put("askedAt", str(o.askedAt)); m.put("recovered", o.recovered); m.put("recoveredAt", str(o.recoveredAt)); m.put("lostAt", str(o.lostAt)); m.put("sendFailed", o.failed); m.put("needsHelp", o.row >= 3); return m;
    }
    private static String str(Instant t) { return t == null ? null : t.toString(); }
}
