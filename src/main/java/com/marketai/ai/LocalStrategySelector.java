package com.marketai.ai;

import com.marketai.strategy.*;

import java.util.*;

/**
 * Looks for each kind of scalp by itself and returns what it found: kind, side, the level that starts it, the level that proves it wrong, target, time limit and a rule score.
 * Which kinds are looked for depends on the kind of market. The rule score (0-100) counts evidence; it is NOT a chance of winning. The limits are starting points to be
 * judged on paper, not proven values. Pure.
 */
public final class LocalStrategySelector {
    private LocalStrategySelector() {}

    public enum Status { READY, WAIT, NO }

    /** trigger is NaN unless status is WAIT. code is the skip code when status is NO. */
    public record Setup(String family, boolean put, Status status, double trigger, double stop, double target, int minutes, int score, String code, String why) {
        double rr(double spot) { return Math.abs(target - spot) / Math.abs(spot - stop); }
    }

    static final double MIN_RISK = 0.8, MAX_RISK = 2.2, MIN_RR = 1.3;
    public static final int MIN_SCORE = 55, MIN_REVERSAL_SCORE = 60;

    /** The kinds worth looking for in this kind of market; an unknown market has none. */
    static Set<String> allowed(String regime, boolean put) {
        return switch (regime == null ? "" : regime) {
            case "TREND_UP" -> put ? Set.of() : Set.of(ScalpFamily.BREAKOUT, ScalpFamily.PULLBACK, ScalpFamily.RETEST, ScalpAi.RECLAIM);
            case "TREND_DOWN" -> put ? Set.of(ScalpFamily.BREAKOUT, ScalpFamily.PULLBACK, ScalpFamily.RETEST, ScalpAi.REJECTION) : Set.of();
            case "SIDEWAYS" -> Set.of(ScalpFamily.RANGE, put ? ScalpAi.REJECTION : ScalpAi.RECLAIM);
            case "BREAKOUT_TRANSITION" -> Set.of(ScalpFamily.BREAKOUT, ScalpFamily.RETEST);
            case "HIGH_VOLATILITY" -> Set.of(ScalpFamily.BREAKOUT);
            case "MIXED" -> Set.of(put ? ScalpAi.REJECTION : ScalpAi.RECLAIM);
            default -> Set.of(); // LOW_VOLATILITY: wait until the market moves again; anything unknown: skip
        };
    }

    /** Every setup that was looked at, best first: ready ones, then ones to wait for, then the rest. */
    public static List<Setup> evaluate(Map<String, Object> d, boolean puts) { return evaluate(d, puts, LocalRules.NOW); }
    static List<Setup> evaluate(Map<String, Object> d, boolean puts, LocalRules rules) {
        var out = new ArrayList<Setup>();
        double spot = LocalAgents.n(d, "price"), r = LocalAgents.n(d, "range1m"), ext = LocalAgents.n(d, "priceVsEma21InRanges"), slope = LocalAgents.n(d, "ema9SlopeRanges5bars");
        if (!(spot > 0 && r > 0) || Double.isNaN(ext) || Double.isNaN(slope) || LocalAgents.map(d.get("localFacts")).isEmpty())
            return List.of(no(ScalpFamily.OTHER, false, "NO_CONFIRMATION", "indicators are missing"));
        String regime = String.valueOf(d.get("regime"));
        for (boolean put : puts ? new boolean[]{false, true} : new boolean[]{false}) {
            var ok = allowed(regime, put);
            if (ok.contains(ScalpFamily.BREAKOUT)) out.add(breakout(d, put, spot, r, regime, rules));
            if (ok.contains(ScalpFamily.PULLBACK)) out.add(pullback(d, put, spot, r));
            if (ok.contains(ScalpFamily.RETEST)) out.add(retest(d, put, spot, r));
            if (ok.contains(ScalpFamily.RANGE)) out.add(range(d, put, spot, r));
            if (ok.contains(put ? ScalpAi.REJECTION : ScalpAi.RECLAIM)) out.add(turn(d, put, spot, r));
        }
        if (out.isEmpty()) out.add(no(ScalpFamily.OTHER, false, "SIDEWAYS", "LOW_VOLATILITY".equals(regime) ? "the market is barely moving: wait until it wakes up" : "no setup is allowed in this kind of market (" + regime.toLowerCase(Locale.ROOT) + ")"));
        out.sort(Comparator.comparing(Setup::status).thenComparing(Comparator.comparingInt(Setup::score).reversed()));
        return List.copyOf(out);
    }

    // ------------------------------------------------------------------ the kinds
    static Setup breakout(Map<String, Object> d, boolean put, double spot, double r, String regime) { return breakout(d, put, spot, r, regime, LocalRules.NOW); }
    static Setup breakout(Map<String, Object> d, boolean put, double spot, double r, String regime, LocalRules rules) {
        int s = put ? -1 : 1; var f = facts(d); String F = ScalpFamily.BREAKOUT;
        if (!trend(d, put) && !"BREAKOUT_TRANSITION".equals(regime)) return no(F, put, "AGAINST_TREND", "the averages do not point this way");
        if (against(d, put)) return no(F, put, "AGAINST_TREND", "the 5-minute trend points the other way");
        var v = FalseBreakoutDetector.judge(d, put, rules.oldBreaks());
        if (v.kind() == FalseBreakoutDetector.Kind.TRAP) return no(F, put, put ? "FAILED_BREAKDOWN" : "FAILED_BREAKOUT", v.why());
        if (v.kind() == FalseBreakoutDetector.Kind.NONE) { // just under a level: wait for it to break
            double near = nearest(d, put, spot, 0.02 * r);
            double away = s * (near - spot) / r;
            return away <= 1.0 && trend(d, put) ? wait(F, put, near + s * 0.1 * r, 45, "price is just short of a level; wait for the break") : no(F, put, "NO_CONFIRMATION", v.why());
        }
        if (v.kind() == FalseBreakoutDetector.Kind.WEAK)
            return v.beyond() > FalseBreakoutDetector.MAX_BEYOND ? no(F, put, "EXTENDED", v.why()) : wait(F, put, LocalAgents.n(f, put ? "lastLow" : "lastHigh") + s * 0.1 * r, 45, v.why() + "; wait for follow-through");
        if (s * (spot - v.level()) < 0.05 * r) return no(F, put, put ? "FAILED_BREAKDOWN" : "FAILED_BREAKOUT", "price has fallen back to the broken level");
        if (v.kind() == FalseBreakoutDetector.Kind.RETEST) { // not the break itself any more: its own stop, time and demand on the option
            if (!allowed(regime, put).contains(ScalpFamily.RETEST)) return no(ScalpFamily.RETEST, put, "NO_CONFIRMATION", "a retest is not traded in this kind of market");
            double low = s * v.level() + LocalAgents.n(f, put ? "retestDown" : "retestUp") * r;
            return finish(d, ScalpFamily.RETEST, put, spot, r, Math.min(s * v.level() - 0.3 * r, low - 0.15 * r) * s, multiple(ScalpFamily.RETEST), common(d, put) + 20, 12, v.why());
        }
        double stop = Math.min(s * v.level() - 0.3 * r, s * spot - MIN_RISK * r) * s;
        int score = common(d, put) + rules.bonus() + (int) Math.min(10, v.beyond() * 10);
        return finish(d, F, put, spot, r, stop, multiple(F), score, "HIGH_VOLATILITY".equals(regime) ? 6 : 9, rules.minBreak(), "a level broke and the close confirms it (" + v.why() + ")");
    }

    static Setup pullback(Map<String, Object> d, boolean put, double spot, double r) {
        int s = put ? -1 : 1; var f = facts(d); String F = ScalpFamily.PULLBACK, side = put ? "Down" : "Up";
        if (!trend(d, put)) return no(F, put, "AGAINST_TREND", "no aligned trend");
        double ext = s * LocalAgents.n(d, "priceVsEma21InRanges");
        if (!Boolean.TRUE.equals(f.get("dipped" + side))) return no(F, put, "NO_CONFIRMATION", "there was no real pullback to the averages");
        if (ext < -0.3 || ext > 1.5) return no(F, put, "EXTENDED", "price is not near its average");
        if (!Boolean.TRUE.equals(f.get("turned" + side)) || !candle(d, put, 0.4, 0.6))
            return wait(F, put, LocalAgents.n(f, put ? "lastLow" : "lastHigh") + s * 0.1 * r, 50, "price pulled back but has not turned yet");
        double stop = LocalAgents.n(f, "dipExtreme" + side) - s * 0.15 * r;
        return finish(d, F, put, spot, r, stop, multiple(F), common(d, put) + 20 + (int) Math.min(5, 3 * LocalAgents.n(f, "dip" + side)), 12, "price dipped to its averages in a trend and turned back");
    }

    static Setup retest(Map<String, Object> d, boolean put, double spot, double r) {
        int s = put ? -1 : 1; var f = facts(d); String F = ScalpFamily.RETEST;
        if (against(d, put)) return no(F, put, "AGAINST_TREND", "the 5-minute trend points the other way");
        double extreme = LocalAgents.n(d, put ? "dayLow" : "dayHigh"), level = Double.NaN;
        for (String k : put ? List.of("prevLow", "openingRangeLow") : List.of("prevHigh", "openingRangeHigh")) {
            double l = LocalAgents.n(d, k), away = s * (spot - l) / r;
            if (away >= 0 && away <= 1.5 && s * (extreme - l) >= r && (Double.isNaN(level) || s * l > s * level)) level = l;
        }
        if (Double.isNaN(level)) return no(F, put, "NO_CONFIRMATION", "price is not back at a level it passed earlier");
        double touch = s * (LocalAgents.n(f, put ? "high6" : "low6") - level) / r; // how close the last candles came to the level
        if (touch > 0.4 || touch < -1.0) return no(F, put, "NO_CONFIRMATION", touch > 0 ? "price has not come back to the level yet" : "price went too far back through the level");
        if (!candle(d, put, 0.45, 0.65)) return wait(F, put, LocalAgents.n(f, put ? "lastLow" : "lastHigh") + s * 0.1 * r, 50, "price is testing a broken level; wait until it turns");
        double stop = Math.min(s * level - 0.5 * r, s * LocalAgents.n(f, put ? "high6" : "low6") - 0.15 * r) * s;
        return finish(d, F, put, spot, r, stop, multiple(F), common(d, put) + 20, 12, "a broken level was tested again and holds");
    }

    static Setup range(Map<String, Object> d, boolean put, double spot, double r) {
        int s = put ? -1 : 1; String F = ScalpFamily.RANGE;
        double near = LocalAgents.n(d, put ? "recentHigh20m" : "recentLow20m"), far = LocalAgents.n(d, put ? "recentLow20m" : "recentHigh20m"), edge = s * (spot - near) / r;
        if (!(s * (far - near) >= 3 * r)) return no(F, put, "SIDEWAYS", "the range is too narrow to pay for the trade");
        if (edge > 1.2 || edge < 0) return no(F, put, "SIDEWAYS", edge < 0 ? "price left the range" : "price is in the middle of the range");
        if (!candle(d, put, 0.4, 0.6)) return no(F, put, "NO_CONFIRMATION", "price has not turned at the edge of the range");
        return finish(d, F, put, spot, r, near - s * 0.3 * r, multiple(F), 40 + strength(d, put) + (int) Math.round(10 * (1.2 - edge)), 10, "price turned at the edge of a sideways range");
    }

    /** RECLAIM (call after a failed fall) and REJECTION (put after a failed rise). */
    static Setup turn(Map<String, Object> d, boolean put, double spot, double r) {
        int s = put ? -1 : 1; var f = facts(d); String F = put ? ScalpAi.REJECTION : ScalpAi.RECLAIM;
        if (!Boolean.TRUE.equals(d.get(put ? "failedBreakoutAbove" : "failedBreakdownBelow"))) return no(F, put, "NO_CONFIRMATION", put ? "no failed rise" : "no failed fall");
        double e9 = LocalAgents.n(d, "ema9_1m");
        if (!(s * (spot - e9) > 0)) return no(F, put, "NO_CONFIRMATION", "price has not taken back its short average");
        if (LocalAgents.n(d, put ? "greenCandlesInARow" : "redCandlesInARow") >= 3) return no(F, put, "NO_CONFIRMATION", "the market is still moving the other way");
        if (!candle(d, put, 0.5, 0.65)) return no(F, put, "NO_CONFIRMATION", "the turning candle is weak");
        double stop = LocalAgents.n(f, put ? "high6" : "low6") + (put ? 0.15 : -0.15) * r;
        return finish(d, F, put, spot, r, stop, multiple(F), 45 + strength(d, put) + (s * LocalAgents.n(d, "ema9SlopeRanges5bars") > 0 ? 8 : 0), 12, put ? "a failed rise was sold and price fell back" : "a failed fall was bought and price came back");
    }

    // ------------------------------------------------------------------ shared pieces
    private static Map<?, ?> facts(Map<String, Object> d) { return LocalAgents.map(d.get("localFacts")); }

    static boolean trend(Map<String, Object> d, boolean put) {
        return (put ? "DOWN" : "UP").equals(d.get("trend5m")) && Boolean.valueOf(!put).equals(d.get("ema9AboveEma21")) && (put ? -1 : 1) * LocalAgents.n(d, "ema9SlopeRanges5bars") > 0;
    }
    static boolean against(Map<String, Object> d, boolean put) { return (put ? "UP" : "DOWN").equals(d.get("trend5m")); }

    static boolean candle(Map<String, Object> d, boolean put, double body, double close) {
        var c = LocalAgents.map(d.get("lastCandle")); double p = LocalAgents.n(c, "closePositionInRange");
        return Boolean.valueOf(!put).equals(c.get("green")) && LocalAgents.n(c, "bodyShare") >= body && (put ? 1 - p : p) >= close;
    }
    /** 0-15 for how decisive the last candle was. */
    private static int strength(Map<String, Object> d, boolean put) {
        var c = LocalAgents.map(d.get("lastCandle")); double p = LocalAgents.n(c, "closePositionInRange"), b = LocalAgents.n(c, "bodyShare");
        return (int) Math.round(Math.max(0, Math.min(15, 7.5 * b + 7.5 * (put ? 1 - p : p))));
    }
    /** 0-55: trend, slope, average price, candle. */
    private static int common(Map<String, Object> d, boolean put) {
        int s = put ? -1 : 1; double vw = s * LocalAgents.n(d, "priceVsVwapInRanges"), slope = s * LocalAgents.n(d, "ema9SlopeRanges5bars");
        return (trend(d, put) ? 20 : 0) + (int) Math.round(Math.max(0, Math.min(10, 5 * slope))) + (vw > 0 ? 10 : 0) + strength(d, put);
    }

    /** The nearest level in the trade's way that is more than min away, or infinity. The high of the candle that just closed is not a level. */
    static double nearest(Map<String, Object> d, boolean put, double spot, double min) {
        int s = put ? -1 : 1; double best = s * Double.POSITIVE_INFINITY; var f = facts(d);
        for (double l : new double[]{LocalAgents.n(d, put ? "recentLow20m" : "recentHigh20m"), LocalAgents.n(f, put ? "dayLowBefore" : "dayHighBefore"), LocalAgents.n(d, put ? "prevLow" : "prevHigh"), LocalAgents.n(d, put ? "openingRangeLow" : "openingRangeHigh")})
            if (!Double.isNaN(l) && s * (l - spot) > min && s * l < s * best) best = l;
        return best;
    }

    /**
     * A setup that was found up to a minute and a half ago, judged again on the picture of now: the kind of market must still allow it, trend and momentum must not have turned, the last candle must
     * not speak against it, and no new level may stand before its target. Null = still valid. It only refuses; levels and price are checked elsewhere. Pure.
     */
    public static String gone(Map<String, Object> d, boolean put, String family, double target) {
        String regime = String.valueOf(d.get("regime")); int s = put ? -1 : 1; double spot = LocalAgents.n(d, "price"), r = LocalAgents.n(d, "range1m"), slope = s * LocalAgents.n(d, "ema9SlopeRanges5bars"); if (!(spot > 0 && r > 0)) return "the picture of the market is missing";
        if (!allowed(regime, put).contains(family)) return "the market changed to " + regime.toLowerCase(Locale.ROOT).replace('_', ' ') + ", which does not allow this kind of trade";
        boolean turn = ScalpFamily.RANGE.equals(family) || ScalpAi.RECLAIM.equals(family) || ScalpAi.REJECTION.equals(family);
        if (!turn && against(d, put)) return "the 5-minute trend turned against it"; if (!turn && !(slope > 0)) return "the momentum is gone"; if (candle(d, !put, 0.6, 0.65)) return "the last candle turned against it";
        double level = turn && ScalpFamily.RANGE.equals(family) ? Double.NaN : nearest(d, put, spot, 0.02 * r); return Double.isFinite(level) && s * (target - level) > 0 ? "a new level stands before the target" : null;
    }

    /** How many times the risk each kind aims for when nothing is in the way. A range trade aims for the other edge instead. */
    static double multiple(String family) { return ScalpFamily.RETEST.equals(family) ? 1.7 : ScalpFamily.RANGE.equals(family) ? Double.POSITIVE_INFINITY : ScalpAi.RECLAIM.equals(family) || ScalpAi.REJECTION.equals(family) ? 1.6 : 1.8; }
    /** The same level and the same sums as in finish(), for a setup that was left out because of LOW_ROOM. Null when they are not known. */
    public static Room room(Map<String, Object> d, boolean put, String family, double stop) {
        double spot = LocalAgents.n(d, "price"), r = LocalAgents.n(d, "range1m"); if (!(spot > 0 && r > 0) || !Double.isFinite(stop)) return null;
        double level = ScalpFamily.RANGE.equals(family) ? LocalAgents.n(d, put ? "recentLow20m" : "recentHigh20m") : nearest(d, put, spot, 0.02 * r);
        return Room.of(put, spot, stop, level, levelName(d, put, level), Math.min(multiple(family) * Math.abs(spot - stop), (put ? -1 : 1) * (level - spot) - 0.15 * r), MIN_RR, multiple(family));
    }
    private static String levelName(Map<String, Object> d, boolean put, double level) {
        String side = put ? "low" : "high"; if (level == LocalAgents.n(facts(d), put ? "dayLowBefore" : "dayHighBefore")) return "today's " + side; if (level == LocalAgents.n(d, put ? "prevLow" : "prevHigh")) return "yesterday's " + side;
        return level == LocalAgents.n(d, put ? "openingRangeLow" : "openingRangeHigh") ? "the opening range " + side : "the " + side + " of the last 20 minutes";
    }

    private static Setup finish(Map<String, Object> d, String family, boolean put, double spot, double r, double stop, double multiple, int score, int minutes, String why) { return finish(d, family, put, spot, r, stop, multiple, score, minutes, MIN_SCORE, why); }
    private static Setup finish(Map<String, Object> d, String family, boolean put, double spot, double r, double stop, double multiple, int score, int minutes, int least, String why) {
        int s = put ? -1 : 1; double risk = s * (spot - stop);
        if (!Double.isFinite(risk) || risk <= 0) return no(family, put, "NO_CONFIRMATION", "no stop level");
        if (risk > MAX_RISK * r) return no(family, put, "EXTENDED", "the level that proves the trade wrong is too far away");
        risk = Math.max(risk, MIN_RISK * r); stop = spot - s * risk;
        boolean range = ScalpFamily.RANGE.equals(family);
        double level = range ? LocalAgents.n(d, put ? "recentLow20m" : "recentHigh20m") : nearest(d, put, spot, 0.02 * r);
        double room = s * (level - spot);
        if (!range && room <= 0.3 * r) return wait(family, put, level + s * 0.1 * r, Math.min(50, score), "a level is right in front of price; wait until it breaks");
        double reward = Math.min(multiple * risk, room - 0.15 * r);
        double target = spot + s * reward;
        if (!(reward >= MIN_RR * risk)) return new Setup(family, put, Status.NO, Double.NaN, stop, spot + s * Math.max(reward, 0), minutes, score, "LOW_ROOM", "a level leaves too little room to the target");
        boolean turn = ScalpAi.RECLAIM.equals(family) || ScalpAi.REJECTION.equals(family);
        score = Math.max(0, Math.min(100, score + (reward >= 1.6 * risk ? 5 : 0)));
        if (score < (turn ? MIN_REVERSAL_SCORE : least)) return new Setup(family, put, Status.NO, Double.NaN, stop, target, minutes, score, "NO_CONFIRMATION", "too little evidence (" + score + " of 100)");
        return new Setup(family, put, Status.READY, Double.NaN, stop, target, minutes, score, null, why);
    }

    private static Setup no(String family, boolean put, String code, String why) { return new Setup(family, put, Status.NO, Double.NaN, Double.NaN, Double.NaN, 0, 0, code, why); }
    private static Setup wait(String family, boolean put, double level, int score, String why) {
        return Double.isFinite(level) ? new Setup(family, put, Status.WAIT, level, Double.NaN, Double.NaN, 8, score, "NO_CONFIRMATION", why) : no(family, put, "NO_CONFIRMATION", why);
    }
}
