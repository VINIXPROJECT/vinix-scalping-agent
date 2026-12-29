package com.marketai.ai;

import java.util.Map;

/**
 * Tells a breakout to trust from one to leave alone: CONFIRMED (a strong close clearly beyond the level, or one that has held for a candle or more), WEAK (beyond the
 * level but not convincing: wait for follow-through), RETEST (it broke a candle or two ago, price touched the level again and now turns away from it with a strong candle), TRAP (price poked
 * through and came back) or NONE. Calls and puts go through the same lines, with the candle mirrored. Reads the finished candle, never the live tick. Pure.
 */
public final class FalseBreakoutDetector {
    private FalseBreakoutDetector() {}

    public enum Kind { NONE, CONFIRMED, RETEST, WEAK, TRAP }
    public record Verdict(Kind kind, double level, double beyond, String why) {}

    static final double MIN_BEYOND = 0.15, MAX_BEYOND = 2.5, MIN_BODY = 0.5, MIN_CLOSE = 0.7, MAX_WICK = 0.35;
    /** For a break that is one or two candles old: it has shown it holds, so its body may be a little smaller than that of a fresh break, but it must still close near its end. */
    static final double OLD_BODY = 0.4, OLD_CLOSE = 0.7;
    /** How near to the level (in normal candles) counts as touching it again, and how deep a wick back through it may go. */
    public static final double TOUCH = 0.1, TOO_DEEP = 1.0;

    public static Verdict judge(Map<String, Object> d, boolean put) { return judge(d, put, false); }
    /** old: local-v3, which trusted every older break whose last candle had the right colour. */
    static Verdict judge(Map<String, Object> d, boolean put, boolean old) {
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
        if (age >= 1 && !old) {
            if (!right) return new Verdict(Kind.WEAK, level, beyond, "the candle after the break went the other way");
            if (!(body >= OLD_BODY)) return new Verdict(Kind.WEAK, level, beyond, "the break holds, but the last candle has too small a body");
            if (!(strong >= OLD_CLOSE)) return new Verdict(Kind.WEAK, level, beyond, "the break holds, but the last candle did not close near its " + (put ? "low" : "high"));
            double back = LocalAgents.n(f, "retest" + side); if (back < -TOO_DEEP) return new Verdict(Kind.WEAK, level, beyond, "price went far back through the level in between");
            return back <= TOUCH ? new Verdict(Kind.RETEST, level, beyond, "the broken level was touched again and held") : new Verdict(Kind.CONFIRMED, level, beyond, "the level broke, has held since, and price goes on with a strong candle");
        }
        if (age >= 1) return right ? new Verdict(Kind.CONFIRMED, level, beyond, "the level broke and has held since") : new Verdict(Kind.WEAK, level, beyond, "the candle after the break went the other way");
        if (!right || !(body >= MIN_BODY) || !(strong >= MIN_CLOSE)) return new Verdict(Kind.WEAK, level, beyond, "the breakout candle is weak");
        return new Verdict(Kind.CONFIRMED, level, beyond, "a strong candle closed clearly beyond the level");
    }
}
