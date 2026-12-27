package com.marketai.strategy;

import java.time.Instant;
import java.util.*;

/**
 * "Not yet, but look again if price gets to X": the AI scalper's waiting setups. The AI names a level; the code watches it on live prices and wakes
 * the AI when it is reached. Reaching the level is only a reason to ask again. It never buys anything. One waiting setup per index.
 */
public final class PendingSetups {
    public enum Status { WAITING, TRIGGERED, EXPIRED }

    public static final class Pending {
        public final String key, symbol, reason; public final boolean put; public final double trigger; public final Instant at, expires;
        volatile Status status = Status.WAITING;
        Pending(String key, String symbol, boolean put, double trigger, Instant at, Instant expires, String reason) {
            this.key = key; this.symbol = symbol; this.put = put; this.trigger = trigger; this.at = at; this.expires = expires; this.reason = reason;
        }
        public Status status() { return status; }
    }

    public static final int MAX_MINUTES = 15;
    private final Map<String, Pending> byKey = new HashMap<>();

    /** Why this level cannot be waited for, or null. A call waits for a rise to the level, a put for a fall. Pure. */
    public static String invalid(boolean put, double trigger, double spot, double range1) {
        if (!(trigger > 0) || !(spot > 0) || !(range1 > 0)) return "no usable level";
        double away = put ? spot - trigger : trigger - spot;
        if (away <= 0) return "the level is already passed";
        if (away > 5 * range1) return "the level is too far away";
        return null;
    }

    public synchronized void add(String key, String symbol, boolean put, double trigger, int minutes, Instant now, String reason) {
        byKey.put(key, new Pending(key, symbol, put, trigger, now, now.plusSeconds(60L * Math.max(3, Math.min(MAX_MINUTES, minutes))), reason));
    }

    public synchronized Pending get(String key) { return byKey.get(key); }

    /** Feeds one live price. Once triggered it stays triggered until it is taken or runs out. */
    public synchronized void price(String key, double px, Instant now) {
        var p = byKey.get(key);
        if (p == null || p.status != Status.WAITING) return;
        if (!now.isBefore(p.expires)) { p.status = Status.EXPIRED; return; }
        if (px > 0 && (p.put ? px <= p.trigger : px >= p.trigger)) p.status = Status.TRIGGERED;
    }

    /** Removes and returns the setup when it has triggered or run out; null while it is still waiting (or there is none). */
    public synchronized Pending take(String key, Instant now) {
        var p = byKey.get(key);
        if (p == null) return null;
        if (!now.isBefore(p.expires.plusSeconds(30))) p.status = Status.EXPIRED; // also a trigger nobody looked at in time
        if (p.status == Status.WAITING) return null;
        return byKey.remove(key);
    }

    public synchronized void clear() { byKey.clear(); }

    public synchronized List<Map<String, Object>> view() {
        var out = new ArrayList<Map<String, Object>>();
        for (var p : byKey.values()) {
            var m = new LinkedHashMap<String, Object>();
            m.put("symbol", p.symbol); m.put("direction", p.put ? "PUT" : "CALL"); m.put("level", p.trigger); m.put("until", p.expires.toString()); m.put("status", p.status.name()); m.put("reason", p.reason);
            out.add(m);
        }
        return out;
    }
}
