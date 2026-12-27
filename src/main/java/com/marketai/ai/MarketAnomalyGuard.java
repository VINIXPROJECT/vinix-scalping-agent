package com.marketai.ai;

import java.time.Instant;
import java.util.*;

/**
 * Plain checks that the picture can be trusted before a local scalp: the price feed is alive and up to date, the index did not jump, and no option's bid-ask gap has
 * suddenly widened. It can only stop a new entry. It never touches an open trade.
 */
public final class MarketAnomalyGuard {
    static final int MAX_CANDLE_AGE_MIN = 2;
    static final double MAX_JUMP = 3.0, MAX_CANDLE = 5.0, SPREAD_JUMP = 2.0, SPREAD_FLOOR = 0.8;

    private final Map<String, double[]> usual = new HashMap<>(); // option -> (usual gap in %, samples)
    private final Deque<Map<String, String>> recent = new ArrayDeque<>();
    private final Map<String, String> last = new HashMap<>();

    /** Why no new trade should start on this index now, or null. nowMinute and candleEndMinute are minutes after midnight, India time. Pure. */
    static String check(Map<String, Object> d, boolean livePrice, int nowMinute, int candleEndMinute) {
        if (!livePrice) return "FEED: there is no live index price";
        if (candleEndMinute >= 0 && nowMinute - candleEndMinute > MAX_CANDLE_AGE_MIN) return "FEED: the last finished candle is " + (nowMinute - candleEndMinute) + " minutes old";
        double spot = LocalAgents.n(d, "price"), r = LocalAgents.n(d, "range1m"), close = LocalAgents.n(LocalAgents.map(d.get("localFacts")), "lastClose");
        if (r > 0 && !Double.isNaN(close) && Math.abs(spot - close) > MAX_JUMP * r) return String.format(Locale.ROOT, "JUMP: the index moved %.1f normal candles in seconds", Math.abs(spot - close) / r);
        if (LocalAgents.n(LocalAgents.map(d.get("lastCandle")), "rangeInRanges") > MAX_CANDLE) return "JUMP: the last candle is far larger than normal; let it settle";
        return null;
    }

    static int minuteOf(Object hhmm) {
        String s = String.valueOf(hhmm);
        return s.matches("\\d\\d:\\d\\d") ? Integer.parseInt(s.substring(0, 2)) * 60 + Integer.parseInt(s.substring(3)) : -1;
    }

    /** Remembers this option's gap and says whether it is suddenly much wider than usual. */
    public synchronized boolean spreadJumped(String option, double spreadPct) {
        if (option == null || !(spreadPct >= 0)) return false;
        var u = usual.computeIfAbsent(option, k -> new double[]{spreadPct, 0});
        boolean jumped = u[1] >= 5 && spreadPct > SPREAD_FLOOR && spreadPct > SPREAD_JUMP * u[0];
        if (!jumped) u[0] += (spreadPct - u[0]) * 0.2; else u[0] += (spreadPct - u[0]) * 0.05; // a lasting change becomes the new normal slowly
        u[1]++;
        return jumped;
    }

    /** Checks and keeps a short list for the dashboard; the same warning on the same index is listed once until it clears. */
    public synchronized String look(String symbol, Map<String, Object> d, boolean livePrice, int nowMinute, Instant now) {
        String why = check(d, livePrice, nowMinute, minuteOf(d.get("lastCandleEnds")));
        String kind = why == null ? null : why.substring(0, why.indexOf(':'));
        if (kind != null && !kind.equals(last.get(symbol))) { recent.addFirst(Map.of("at", now.toString(), "symbol", symbol, "why", why.substring(why.indexOf(':') + 2))); while (recent.size() > 20) recent.removeLast(); }
        if (kind == null) last.remove(symbol); else last.put(symbol, kind);
        return why;
    }

    public synchronized void newDay() { usual.clear(); recent.clear(); last.clear(); }
    public synchronized List<Map<String, String>> recent() { return List.copyOf(recent); }
}
