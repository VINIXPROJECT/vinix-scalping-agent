package com.marketai.strategy;

import com.marketai.ai.ScalpAi;

import java.util.Locale;
import java.util.Map;

/**
 * The fixed checks a scalp must pass after the AI has said "buy". The AI is told the same things, but being told is not a guarantee, so the
 * code checks the plain contradictions itself. It can only refuse a trade, never create or change one. Pure.
 */
public final class ScalpEntryValidator {
    private ScalpEntryValidator() {}

    private static double num(Map<String, Object> d, String k) { return d.get(k) instanceof Number n ? n.doubleValue() : Double.NaN; }

    private static boolean tight(double room, double risk) { return risk > 0 && room < 0.7 * risk; }
    /**
     * Points to the nearest level in the trade's way. earlier: the day's low or high as it was before the last candle. The low that a break has just made is the break itself, not a support
     * that held. Without that reading the day's low or high of now is used.
     */
    private static double room(ScalpAi.Decision dec, ScalpIndicators.Snap snap, boolean earlier) {
        var d = snap.data(); boolean put = dec.put(); double room = Double.POSITIVE_INFINITY, day = num(d, put ? "dayLow" : "dayHigh");
        if (earlier && d.get("localFacts") instanceof Map<?, ?> f && f.get(put ? "dayLowBefore" : "dayHighBefore") instanceof Number n) day = n.doubleValue();
        for (double level : new double[]{num(d, put ? "recentLow20m" : "recentHigh20m"), day, num(d, put ? "prevLow" : "prevHigh"), num(d, put ? "openingRangeLow" : "openingRangeHigh")}) {
            double away = put ? snap.spot() - level : level - snap.spot();
            if (away > 0.3 * snap.range1()) room = Math.min(room, away); // nearer than that the level is being tested right now, not in the way
        }
        return room;
    }
    /** Only the day's newest low or high is close: good enough on paper; a real order still keeps the older, stricter reading. */
    public static boolean paperOnly(ScalpAi.Decision dec, ScalpIndicators.Snap snap) { return tight(room(dec, snap, false), Math.abs(snap.spot() - dec.stop())); }

    /** The same with the option's last minute, judged by the one rule of its kind (ScalpFamily.premium): what chose the option and what buys it can no longer disagree. */
    public static String check(ScalpAi.Decision dec, ScalpIndicators.Snap snap, Double premiumChangePct, Double lastMinutePct) {
        String no = ScalpFamily.premium(ScalpFamily.of(dec, snap), premiumChangePct, lastMinutePct); String other = check(dec, snap, premiumChangePct); return other != null ? other : no;
    }
    /** @param premiumChangePct how the chosen option's price moved over about 5 minutes, or null when unknown (then the trade is refused)
     *  @return null when the trade may go on, otherwise "CODE: reason" */
    public static String check(ScalpAi.Decision dec, ScalpIndicators.Snap snap, Double premiumChangePct) { return check(dec, snap, premiumChangePct, false); }
    /** The entry check exactly as local-v3 had it: the five-minute move of the option only, and the kinds as they were told apart then. For the comparison with the old rules and for rules that were made under it. */
    public static String checkBefore(ScalpAi.Decision dec, ScalpIndicators.Snap snap, Double premiumChangePct) { return check(dec, snap, premiumChangePct, true); }
    private static String check(ScalpAi.Decision dec, ScalpIndicators.Snap snap, Double premiumChangePct, boolean old) {
        var d = snap.data();
        boolean put = dec.put();
        String family = ScalpFamily.of(dec, snap, old);
        boolean reversal = dec.setup() != null || ScalpFamily.RANGE.equals(family);
        String regime = String.valueOf(d.get("regime")), trend = String.valueOf(d.get("trend5m"));
        boolean broke = ScalpFamily.broke(snap, put);
        if (!reversal && !broke && "SIDEWAYS".equals(regime)) return "SIDEWAYS: price is going sideways and no level has broken";
        if (!broke && "LOW_VOLATILITY".equals(regime)) return "LOW_VOLATILITY: the market is barely moving";
        if ("HIGH_VOLATILITY".equals(regime)) { // judged on what the market did, not on how sure the AI says it is
            if (!reversal && !broke) return "HIGH_VOLATILITY: a wild market needs a level that has really broken";
            if (premiumChangePct == null || premiumChangePct <= 0) return "HIGH_VOLATILITY: a wild market needs an option price that is already rising";
            if (!reversal && !(put ? "DOWN" : "UP").equals(trend)) return "HIGH_VOLATILITY: a wild market needs the 5-minute trend on the same side";
        }
        if (!put && Boolean.TRUE.equals(d.get("failedBreakoutAbove"))) return "FAILED_BREAKOUT: price just failed above the 20-minute high";
        if (put && Boolean.TRUE.equals(d.get("failedBreakdownBelow"))) return "FAILED_BREAKDOWN: price just failed below the 20-minute low";
        double vw = num(d, "priceVsVwapInRanges"), ext = num(d, "priceVsEma21InRanges");
        if (!reversal && (put ? "UP".equals(trend) && vw > 0 : "DOWN".equals(trend) && vw < 0)) return "AGAINST_TREND: the 5-minute trend and the average price both point the other way";
        if (put ? ext < -3.5 : ext > 3.5) return String.format(Locale.ROOT, "EXTENDED: price is already %.1fx the normal range from its EMA21", Math.abs(ext));
        if (premiumChangePct == null) return "PREMIUM_UNKNOWN: no option price from about 5 minutes ago to compare with";
        double least = ScalpFamily.rules(family).minPremiumPct();
        if (ScalpFamily.BREAKOUT.equals(family) ? premiumChangePct <= least : premiumChangePct < least)
            return String.format(Locale.ROOT, "PREMIUM_NOT_CONFIRMING: the option moved %+.1f%% in the last 5 minutes; this kind of trade (%s) needs %s%.0f%%", premiumChangePct, ScalpFamily.rules(family).label().toLowerCase(Locale.ROOT), ScalpFamily.BREAKOUT.equals(family) ? "more than " : "at least ", least);
        double risk = Math.abs(snap.spot() - dec.stop()), room = room(dec, snap, true);
        if (tight(room, risk)) return String.format(Locale.ROOT, "LOW_ROOM: a strong level is only %.1fx the risk away", room / risk);
        return null;
    }
}
