package com.marketai.ai;

import java.util.Map;

/**
 * Tells a breakout to trust from one to leave alone: CONFIRMED (a strong close clearly beyond the level, or one that has held for a candle or more), WEAK (beyond the
 * level but not convincing: wait for follow-through), TRAP (price poked through and came back) or NONE. Reads the finished candle, never the live tick. Pure.
 */
public final class FalseBreakoutDetector {
    private FalseBreakoutDetector() {}

    public enum Kind { NONE, CONFIRMED, WEAK, TRAP }
    public record Verdict(Kind kind, double level, double beyond, String why) {}

    static final double MIN_BEYOND = 0.15, MAX_BEYOND = 2.5, MIN_BODY = 0.5, MIN_CLOSE = 0.7, MAX_WICK = 0.35;

    public static Verdict judge(Map<String, Object> d, boolean put) {
        var f = LocalAgents.map(d.get("localFacts")); var c = LocalAgents.map(d.get("lastCandle"));
        if (Boolean.TRUE.equals(d.get(put ? "failedBreakdownBelow" : "failedBreakoutAbove")))
            return new Verdict(Kind.TRAP, Double.NaN, Double.NaN, "price went through the 20-minute level and came back");
        String side = put ? "Down" : "Up";
        double level = LocalAgents.n(f, "broken" + side), beyond = LocalAgents.n(f, "beyond" + side), age = LocalAgents.n(f, "brokenAge" + side);
        if (Double.isNaN(level)) return new Verdict(Kind.NONE, Double.NaN, Double.NaN, "no level broken");
        double close = LocalAgents.n(c, "closePositionInRange"), strong = put ? 1 - close : close, wick = LocalAgents.n(f, put ? "lowerWick" : "upperWick"), body = LocalAgents.n(c, "bodyShare");
        boolean right = Boolean.valueOf(!put).equals(c.get("green"));
        if (beyond > MAX_BEYOND) return new Verdict(Kind.WEAK, level, beyond, "price is already far beyond the level");
        if (beyond < MIN_BEYOND) return new Verdict(Kind.WEAK, level, beyond, "price closed only just beyond the level");
        if (wick > MAX_WICK) return new Verdict(Kind.WEAK, level, beyond, "a long wick shows price was pushed back");
        if (age >= 1) return right ? new Verdict(Kind.CONFIRMED, level, beyond, "the level broke and has held since") : new Verdict(Kind.WEAK, level, beyond, "the candle after the break went the other way");
        if (!right || !(body >= MIN_BODY) || !(strong >= MIN_CLOSE)) return new Verdict(Kind.WEAK, level, beyond, "the breakout candle is weak");
        return new Verdict(Kind.CONFIRMED, level, beyond, "a strong candle closed clearly beyond the level");
    }
}
