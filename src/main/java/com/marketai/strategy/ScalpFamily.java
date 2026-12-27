package com.marketai.strategy;

import com.marketai.ai.ScalpAi;

import java.util.*;

/**
 * The kinds of scalp. Each has its own conditions (checked here from the numbers, not taken from the AI's word), its own time limit, its own demand on the option price,
 * and its own paper record (Shadow.family). The AI names the kind it means; when the facts do not fit that kind, the kind they do fit is used, and OTHER when none fits.
 * Only the kinds marked live may ever become a real order, and only for calls. The time limits and premium limits are starting points, not proven values. Pure.
 */
public final class ScalpFamily {
    private ScalpFamily() {}

    /** minPremiumPct: how far the option may have moved over about 5 minutes; a breakout needs a rise, a reversal may start from a fall. */
    public record Rules(String id, String label, int minMinutes, int maxMinutes, double minPremiumPct, boolean live) {}

    public static final String BREAKOUT = "BREAKOUT", PULLBACK = "PULLBACK", RETEST = "RETEST", RANGE = "RANGE", OTHER = "OTHER";
    private static final Map<String, Rules> ALL = new LinkedHashMap<>();
    static {
        for (var r : List.of(new Rules(BREAKOUT, "Breakout", 5, 12, 0, true), new Rules(PULLBACK, "Pullback in a trend", 8, 20, -2, true),
                new Rules(RETEST, "Breakout and retest", 8, 20, -2, true), new Rules(RANGE, "Range edge", 5, 15, -5, false),
                new Rules(ScalpAi.RECLAIM, "Failed fall", 5, 20, -5, false), new Rules(ScalpAi.REJECTION, "Failed rise", 5, 20, -5, false),
                new Rules(OTHER, "Other momentum", 5, 20, -2, false))) ALL.put(r.id(), r);
    }

    public static Rules rules(String id) { return ALL.getOrDefault(id == null ? OTHER : id, ALL.get(OTHER)); }
    public static boolean live(String id) { return id != null && ALL.containsKey(id) && ALL.get(id).live(); }
    /** The AI's word for a kind it may name itself, or null. */
    public static String named(String raw) { String s = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT); return List.of(BREAKOUT, PULLBACK, RETEST, RANGE).contains(s) ? s : null; }

    @SuppressWarnings("unchecked") private static Map<String, Object> facts(Map<String, Object> d) { return d.get("localFacts") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of(); }
    private static double num(Map<String, Object> d, String k) { return d.get(k) instanceof Number n ? n.doubleValue() : Double.NaN; }

    public static boolean broke(ScalpIndicators.Snap snap, boolean put) { return snap.events().stream().anyMatch(e -> e.startsWith("broke ") && e.contains(put ? "low" : "high")); }

    static boolean fits(String id, ScalpAi.Decision dec, ScalpIndicators.Snap snap) {
        var d = snap.data(); boolean put = dec.put(); int side = put ? -1 : 1; double range = snap.range1(), spot = snap.spot();
        boolean candle = d.get("lastCandle") instanceof Map<?, ?> c && c.get("green") instanceof Boolean g && g == !put; // the last candle closed in the trade's direction
        switch (id) {
            case BREAKOUT: return broke(snap, put) || dec.reason() != null && dec.reason().startsWith("LOCAL ") && !Double.isNaN(num(facts(d), put ? "brokenDown" : "brokenUp")); // the local scalper also takes a break that has held for a candle or two
            case RETEST: { // a level was passed earlier today, price came back to it and turned again
                if (!candle) return false;
                double extreme = num(d, put ? "dayLow" : "dayHigh");
                for (String k : put ? List.of("prevLow", "openingRangeLow") : List.of("prevHigh", "openingRangeHigh")) {
                    double level = num(d, k), away = side * (spot - level) / range;
                    if (away >= 0 && away <= 1.5 && side * (extreme - level) >= range) return true;
                }
                return false;
            }
            case PULLBACK: { // the trend is on our side and price is back near its average, not far beyond it
                double ext = side * num(d, "priceVsEma21InRanges");
                return candle && (put ? "DOWN" : "UP").equals(d.get("trend5m")) && Boolean.valueOf(!put).equals(d.get("ema9AboveEma21")) && ext >= -0.3 && ext <= 1.5;
            }
            case RANGE: { // sideways market, price at the near edge, target inside the range
                double edge = num(d, put ? "distToRecentHighInRanges" : "distToRecentLowInRanges");
                return candle && "SIDEWAYS".equals(d.get("regime")) && edge <= 1.2 && (put ? dec.target() >= num(d, "recentLow20m") : dec.target() <= num(d, "recentHigh20m"));
            }
            default: return false;
        }
    }

    public static String of(ScalpAi.Decision dec, ScalpIndicators.Snap snap) {
        if (dec.setup() != null) return dec.setup();
        if (dec.family() != null && fits(dec.family(), dec, snap)) return dec.family();
        for (String id : List.of(BREAKOUT, RETEST, PULLBACK, RANGE)) if (fits(id, dec, snap)) return id;
        return OTHER;
    }

    public static int minutes(String id, int asked) { var r = rules(id); return Math.max(r.minMinutes(), Math.min(r.maxMinutes(), asked)); }

    /** What the trade looked like at the entry, for the comparison of stricter settings (see WhatIf). */
    public static Map<String, Double> facts(ScalpAi.Decision dec, ScalpIndicators.Snap snap, double spot, Double premiumMove, Double answerSeconds) {
        var d = snap.data(); var m = new LinkedHashMap<String, Double>(); int side = dec.put() ? -1 : 1;
        double risk = Math.abs(spot - dec.stop()), reward = Math.abs(dec.target() - spot);
        if (risk > 0) m.put("rewardToRisk", reward / risk);
        double ext = side * num(d, "priceVsEma21InRanges"); if (!Double.isNaN(ext)) m.put("extension", ext);
        if (premiumMove != null) m.put("premium5m", premiumMove);
        if (answerSeconds != null) m.put("answerSeconds", answerSeconds);
        boolean clear = true;
        for (String k : dec.put() ? List.of("recentLow20m", "dayLow", "prevLow", "openingRangeLow") : List.of("recentHigh20m", "dayHigh", "prevHigh", "openingRangeHigh")) {
            double away = side * (num(d, k) - spot);
            if (away > 0.3 * snap.range1() && away < reward) clear = false;
        }
        m.put("clearPath", clear ? 1.0 : 0.0);
        return m;
    }
}
