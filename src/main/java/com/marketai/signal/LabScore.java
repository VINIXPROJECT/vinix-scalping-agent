package com.marketai.signal;

import java.util.*;

/**
 * Counts the evidence for a VWAP or EMA idea: candle, VWAP slope, averages, order flow, buying balance, busiest price, zones and the option's own move.
 * 0-100, not a chance of winning. Something unknown earns nothing. The option's last minute and two of the three EMA pairs must be known. The option must be moving the right way, and a zone in the way ends the idea. Pure.
 */
public final class LabScore {
    private LabScore() {}

    public static final int MIN = 60, PAIRS = EmaCross.SHORT, PAIRS_NEEDED = 2;
    /** null = unknown. emaKnown / emaFor: how many of the three EMA pairs are known, and how many of those are on our side. flowAgree: share of signs on our side; cvd: balance of the last 5 minutes, plus = our side; poc: 1 our side, -1 against; zones in normal candles; premium: the option's last-minute move in %. */
    public record Input(double candle, double slope, int emaKnown, int emaFor, boolean freshCross, Double flowAgree, Double cvd, Integer poc, Double zoneBehind, Double zoneAhead, Double premium) {}
    public record Result(int score, String refusal, List<String> reasons) { public boolean ok() { return refusal == null; } }

    public static Result of(Input x) {
        var why = new ArrayList<String>(); double s = 0;
        s += 15 * clamp(x.candle()); s += 10 * clamp(x.slope() / 1.0); if (x.slope() > 0.2) why.add("VWAP is moving our way");
        s += 20.0 * Math.min(x.emaFor(), x.emaKnown()) / PAIRS; why.add(x.emaKnown() == 0 ? "EMAs not known yet" : x.emaFor() + " of " + PAIRS + " EMA pairs agree" + (x.emaKnown() < PAIRS ? ", only " + x.emaKnown() + " known" : ""));
        if (x.freshCross()) { s += 5; why.add("a fresh EMA cross"); }
        if (x.flowAgree() != null) { s += 20 * x.flowAgree(); why.add(Math.round(x.flowAgree() * 100) + "% of the order-flow signs agree"); } else why.add("order flow not known");
        if (x.cvd() != null) { s += 10 * clamp(x.cvd() / 0.3); why.add(x.cvd() > 0 ? "hurried trades of the last 5 minutes are on our side (estimated)" : "hurried trades of the last 5 minutes are against us (estimated)"); }
        if (x.poc() != null && x.poc() > 0) { s += 5; why.add("on the right side of the busiest price"); }
        if (x.zoneBehind() != null && x.zoneBehind() <= 3) { s += 5; why.add("a zone right behind the entry"); }
        if (x.premium() != null && x.premium() > 0) { s += 10; why.add(String.format(Locale.ROOT, "the option rose %.1f%% in the last minute", x.premium())); }
        int score = (int) Math.round(Math.max(0, Math.min(100, s)));
        String no = x.premium() == null || !Double.isFinite(x.premium()) ? "the option's move of the last minute is not known"
                : x.premium() <= 0 ? "the option is not rising with the index"
                : x.emaKnown() < PAIRS_NEEDED ? "only " + x.emaKnown() + " of " + PAIRS + " EMA pairs are known"
                : x.zoneAhead() != null && x.zoneAhead() > 0 && x.zoneAhead() < 1.2 ? "a zone on the other side is right in the way"
                : x.flowAgree() != null && x.flowAgree() < 0.4 ? "order flow points the other way"
                : score < MIN ? "too little evidence (" + score + " of 100, needs " + MIN + ")" : null;
        return new Result(score, no, List.copyOf(why));
    }
    private static double clamp(double v) { return Double.isFinite(v) ? Math.max(0, Math.min(1, v)) : 0; }
}
