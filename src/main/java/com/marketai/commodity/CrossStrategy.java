package com.marketai.commodity;

import java.util.*;

/**
 * Price closes above the 50 EMA, and a later candle confirms it with a bullish pattern or with a pullback that turned up again: buy. A sell is exactly the same in the mirror: a close below
 * the line, confirmed by a bearish pattern or by a return to the crossing price that turned down again. It never trades on the crossing candle itself. Momentum, volume and Fibonacci are not
 * asked for. Finished candles only. Pure.
 * ema-cross-both (in use since 30 Dec 2026) buys and sells, with the stop on the other side of the 50 EMA: a little below the line for a buy, a little above it for a sell.
 * ema-cross-regime (commodity-v6, the main desk's default since 30 Dec 2026 evening) is ema-cross-both with the Market type agent as a required check: a buy only in a
 * confirmed up trend, a sell only in a confirmed down trend (RegimeGate). Entry, stop and target are exactly those of ema-cross-both, so the two can be compared fairly.
 * Kept as they were, to compare and to go back to: ema-cross-both-close (the stop is the close of the crossing candle) and ema-cross (the same stop, buy only).
 */
public final class CrossStrategy {
    public static final String ID = "ema-cross", NAME = "50 EMA cross, buy only", VERSION = "commodity-v3";
    public static final String BOTH = "ema-cross-both", BOTH_NAME = "50 EMA cross, buy and sell", BOTH_VERSION = "commodity-v5";
    public static final String CLOSE = "ema-cross-both-close", CLOSE_NAME = "50 EMA cross, buy and sell, stop at the crossing price", CLOSE_VERSION = "commodity-v4";
    public static final String REGIME = "ema-cross-regime", REGIME_NAME = "50 EMA cross, buy and sell, only with the market type", REGIME_VERSION = "commodity-v6";
    private CrossStrategy() { }

    /** The first version of the stop: the close of the crossing candle. The strategy lab reads this one too. */
    public static EmaFibStrategy.Decision look(Series s, int i, int side, CommodityConfig k, CommoditySpec spec) { return look(s, i, side, k, spec, false); }
    /** line = the stop goes behind the 50 EMA instead. */
    static EmaFibStrategy.Decision look(Series s, int i, int side, CommodityConfig k, CommoditySpec spec, boolean line) {
        if (i < EmaFibStrategy.warmUp(k) || i >= s.n) return none(side, s, i, "Not enough candles yet");
        boolean buy = side > 0; var m = buy ? s : s.mirror(); String over = buy ? "above" : "below", wait = "Waiting for a " + (buy ? "bullish candle or a pullback" : "bearish candle or a return to the crossing price") + " to confirm it."; // m = the candles as this side sees them
        double atr = s.atr[i], price = s.c[i]; if (!Double.isFinite(s.ema[i]) || !(atr > 0)) return none(side, s, i, "The averages are not ready yet");
        if (m.c[i] <= m.ema[i]) return none(side, s, i, "Price is " + (buy ? "below" : "above") + " the 50 EMA. A " + (buy ? "buy" : "sell") + " needs a cross to " + over + " it.");
        int x = i; while (x > 0 && !(m.c[x - 1] <= m.ema[x - 1])) x--; if (x < k.ema) return none(side, s, i, "The last cross is too old");
        int age = i - x; if (age > k.crossWait) return none(side, s, i, "Price crossed " + over + " the 50 EMA " + age + " candles ago: too late to follow. Waiting for a new cross.");
        double behind = side * (line ? m.ema[i] - k.bufferAtr * atr : m.c[x]), stop = buy ? spec.down(behind) : spec.up(behind);
        if (age == 0) return state(EmaFibStrategy.State.WAIT, side, s, i, x, stop, 0, List.of(), "Price has just closed " + over + " the 50 EMA at " + s.c[x] + ". " + wait);

        String pattern = pattern(m, i, atr), back = pattern == null && pullback(m, x, i, atr, k) ? "Price pulled back to the crossing price and turned up again" : null, sure = pattern != null ? pattern : back; if (!buy) sure = SellWords.of(sure);
        if (sure == null && age < k.crossWait) return state(EmaFibStrategy.State.WAIT, side, s, i, x, stop, 0, List.of(), "Price crossed " + over + " the 50 EMA " + ago(age) + ". " + wait);
        var checks = new ArrayList<Check>(); checks.add(Check.of("50 EMA cross", true, "Closed " + over + " the line " + ago(age) + " at " + s.c[x]));
        checks.add(Check.of("Confirmation", sure != null, sure != null ? sure : "No " + (buy ? "bullish candle and no pullback" : "bearish candle and no return to the crossing price") + " within " + k.crossWait + " candles"));
        checks.add(stopCheck("Stop", side, price, stop, atr, k, line));
        var bad = checks.stream().filter(c -> !c.passed()).toList();
        return state(bad.isEmpty() ? EmaFibStrategy.State.READY : EmaFibStrategy.State.REFUSED, side, s, i, x, stop, EmaFibStrategy.target(price, stop, side, k, spec), List.copyOf(checks),
                bad.isEmpty() ? "All signal checks passed" : bad.stream().map(c -> c.name() + ": " + c.text()).reduce((a, b) -> a + ". " + b).orElse(""));
    }

    /** Asked again for the price that was really paid. */
    static List<Check> fillChecks(EmaFibStrategy.Decision d, double entry, CommodityConfig k) { return fillChecks(d, entry, k, false); }
    static List<Check> fillChecks(EmaFibStrategy.Decision d, double entry, CommodityConfig k, boolean line) {
        return List.of(stopCheck("Stop after the fill", d.side(), entry, d.stop(), d.atr(), k, line), Check.of("Price has not run away", Math.abs(entry - d.price()) <= 0.5 * d.atr(), "At most half a normal candle from the signal price"));
    }
    private static Check stopCheck(String name, int side, double entry, double stop, double atr, CommodityConfig k, boolean line) {
        String where = line ? (side > 0 ? "just below" : "just above") + " the 50 EMA" : "the close of the crossing candle";
        double r = side * (entry - stop) / atr; boolean ok = r >= k.crossMinStopAtr - 1e-9 && r <= k.maxStopAtr + 1e-9;
        return Check.of(name, ok, r <= 0 ? "Price is not " + (side > 0 ? "above" : "below") + " the stop, which is " + where + " (" + stop + ")" : r < k.crossMinStopAtr ? String.format(Locale.ROOT, "Too close: %.2f normal candles from " + (line ? "the stop at the 50 EMA" : "the crossing price") + " (needs %.1f)", r, k.crossMinStopAtr)
                : ok ? String.format(Locale.ROOT, (line ? where.replace("just", "Just") : "At " + where) + ", %.1f normal candles away", r) : String.format(Locale.ROOT, "Too far away: %.1f normal candles (limit %.0f)", r, k.maxStopAtr));
    }

    /** The bullish pattern that ends on candle i, or null. */
    static String pattern(Series s, int i, double atr) {
        if (i < 2) return null; double o = s.o[i], h = s.h[i], l = s.l[i], c = s.c[i], range = h - l, body = c - o; if (!(range > 0) || !(body > 0)) return null;
        double before = s.c[i - 1] - s.o[i - 1], first = s.c[i - 2] - s.o[i - 2];
        if (before < 0 && o <= s.c[i - 1] && c >= s.o[i - 1] && body > -before) return "Bullish engulfing candle";
        if (first < 0 && -first >= 0.4 * atr && Math.abs(before) <= -0.4 * first && Math.max(s.o[i - 1], s.c[i - 1]) <= s.o[i - 2] + first / 2 && c >= s.o[i - 2] + first / 2) return "Morning star";
        if (range >= 0.5 * atr && o - l >= 2 * body && h - c <= 0.25 * range) return "Hammer";
        return range >= 0.8 * atr && body >= 0.6 * range && h - c <= 0.2 * range ? "Strong bullish candle" : null;
    }
    /** First away from the crossing price, then back close to it or to the line without a close below the line, and now a rising candle above the crossing price. */
    static boolean pullback(Series s, int x, int i, double atr, CommodityConfig k) {
        boolean away = false, back = false; for (int j = x + 1; j <= i; j++) { if (away && s.l[j] <= Math.max(s.c[x], s.ema[j]) + k.retestAtr * atr) back = true; if (s.h[j] - s.c[x] >= k.awayAtr * atr) away = true; }
        return back && s.c[i] > s.o[i] && s.c[i] > s.c[i - 1] && s.c[i] > s.c[x];
    }
    private static String ago(int n) { return n == 1 ? "1 candle ago" : n + " candles ago"; }
    private static EmaFibStrategy.Decision state(EmaFibStrategy.State st, int side, Series s, int i, int x, double stop, double target, List<Check> c, String text) { return new EmaFibStrategy.Decision(st, side, s.at[i], s.at[x], s.c[i], stop, target, s.atr[i], null, c, text); }
    private static EmaFibStrategy.Decision none(int side, Series s, int i, String why) { return new EmaFibStrategy.Decision(EmaFibStrategy.State.NONE, side, i >= 0 && i < s.n ? s.at[i] : null, null, 0, 0, 0, 0, null, List.of(), why); }

    /* ---------- which rule is in use ---------- */
    static boolean cross(String rule) { return !EmaFibStrategy.ID.equals(rule); }
    static boolean buyOnly(String rule) { return cross(rule) && !BOTH.equals(rule) && !CLOSE.equals(rule) && !REGIME.equals(rule); }
    /** Does the Market type agent have to agree? */
    static boolean regime(String rule) { return REGIME.equals(rule); }
    /** Is the stop behind the 50 EMA? */
    static boolean line(String rule) { return BOTH.equals(rule) || REGIME.equals(rule); }
    /** All sets of rules, the one of now first. */
    static final List<String> RULES = List.of(REGIME, BOTH, CLOSE, ID, EmaFibStrategy.ID);
    static String name(String rule) { return !cross(rule) ? EmaFibStrategy.NAME : buyOnly(rule) ? NAME : regime(rule) ? REGIME_NAME : line(rule) ? BOTH_NAME : CLOSE_NAME; }
    static String version(String rule) { return !cross(rule) ? EmaFibStrategy.VERSION : buyOnly(rule) ? VERSION : regime(rule) ? REGIME_VERSION : line(rule) ? BOTH_VERSION : CLOSE_VERSION; }
    static EmaFibStrategy.Decision look(String rule, Series s, int i, int side, CommodityConfig k, CommoditySpec spec) { return side < 0 && buyOnly(rule) ? none(side, s, i, "This strategy only buys, so there is no sell signal") : cross(rule) ? look(s, i, side, k, spec, line(rule)) : EmaFibStrategy.look(s, i, side, k, spec); }
    static List<Check> fillChecks(String rule, EmaFibStrategy.Decision d, double entry, double target, CommodityConfig k) { return cross(rule) ? fillChecks(d, entry, k, line(rule)) : EmaFibStrategy.fillChecks(d, entry, target, k); }
}
