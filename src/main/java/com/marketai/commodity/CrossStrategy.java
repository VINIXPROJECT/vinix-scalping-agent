package com.marketai.commodity;

import java.util.*;

/**
 * Buy only: price closes above the 50 EMA, and a later candle confirms it with a bullish pattern or with a pullback that turned up again. The stop is the close of the candle that made
 * the cross. On that candle itself the entry and the stop would be the same price, so it never trades on it. Momentum, volume and Fibonacci are not asked for. Finished candles only. Pure.
 */
public final class CrossStrategy {
    public static final String ID = "ema-cross", NAME = "50 EMA cross, buy only", VERSION = "commodity-v3";
    private CrossStrategy() { }

    public static EmaFibStrategy.Decision look(Series s, int i, int side, CommodityConfig k, CommoditySpec spec) {
        if (side < 0) return none(side, s, i, "This strategy only buys, so there is no sell signal");
        if (i < EmaFibStrategy.warmUp(k) || i >= s.n) return none(side, s, i, "Not enough candles yet");
        double atr = s.atr[i], price = s.c[i]; if (!Double.isFinite(s.ema[i]) || !(atr > 0)) return none(side, s, i, "The averages are not ready yet");
        if (price <= s.ema[i]) return none(side, s, i, "Price is below the 50 EMA. A buy needs a cross to above it.");
        int x = i; while (x > 0 && !(s.c[x - 1] <= s.ema[x - 1])) x--; if (x < k.ema) return none(side, s, i, "The last cross is too old");
        int age = i - x; if (age > k.crossWait) return none(side, s, i, "Price crossed above the 50 EMA " + age + " candles ago: too late to follow. Waiting for a new cross.");
        double stop = spec.down(s.c[x]);
        if (age == 0) return state(EmaFibStrategy.State.WAIT, s, i, x, stop, 0, List.of(), "Price has just closed above the 50 EMA at " + s.c[x] + ". Waiting for a bullish candle or a pullback to confirm it.");

        String pattern = pattern(s, i, atr), back = pattern == null && pullback(s, x, i, atr, k) ? "Price pulled back to the crossing price and turned up again" : null, sure = pattern != null ? pattern : back;
        if (sure == null && age < k.crossWait) return state(EmaFibStrategy.State.WAIT, s, i, x, stop, 0, List.of(), "Price crossed above the 50 EMA " + ago(age) + ". Waiting for a bullish candle or a pullback to confirm it.");
        var checks = new ArrayList<Check>(); checks.add(Check.of("50 EMA cross", true, "Closed above the line " + ago(age) + " at " + s.c[x]));
        checks.add(Check.of("Confirmation", sure != null, sure != null ? sure : "No bullish candle and no pullback within " + k.crossWait + " candles"));
        checks.add(stopCheck("Stop", price, stop, atr, k));
        var bad = checks.stream().filter(c -> !c.passed()).toList();
        return state(bad.isEmpty() ? EmaFibStrategy.State.READY : EmaFibStrategy.State.REFUSED, s, i, x, stop, EmaFibStrategy.target(price, stop, 1, k, spec), List.copyOf(checks),
                bad.isEmpty() ? "All signal checks passed" : bad.stream().map(c -> c.name() + ": " + c.text()).reduce((a, b) -> a + ". " + b).orElse(""));
    }

    /** Asked again for the price that was really paid. */
    static List<Check> fillChecks(EmaFibStrategy.Decision d, double entry, CommodityConfig k) {
        return List.of(stopCheck("Stop after the fill", entry, d.stop(), d.atr(), k), Check.of("Price has not run away", Math.abs(entry - d.price()) <= 0.5 * d.atr(), "At most half a normal candle from the signal price"));
    }
    private static Check stopCheck(String name, double entry, double stop, double atr, CommodityConfig k) {
        double r = (entry - stop) / atr; boolean ok = r >= k.crossMinStopAtr - 1e-9 && r <= k.maxStopAtr + 1e-9;
        return Check.of(name, ok, r <= 0 ? "Price is not above the stop, which is the close of the crossing candle (" + stop + ")" : r < k.crossMinStopAtr ? String.format(Locale.ROOT, "Too close: %.2f normal candles from the crossing price (needs %.1f)", r, k.crossMinStopAtr)
                : ok ? String.format(Locale.ROOT, "At the close of the crossing candle, %.1f normal candles away", r) : String.format(Locale.ROOT, "Too far away: %.1f normal candles (limit %.0f)", r, k.maxStopAtr));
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
    private static EmaFibStrategy.Decision state(EmaFibStrategy.State st, Series s, int i, int x, double stop, double target, List<Check> c, String text) { return new EmaFibStrategy.Decision(st, 1, s.at[i], s.at[x], s.c[i], stop, target, s.atr[i], null, c, text); }
    private static EmaFibStrategy.Decision none(int side, Series s, int i, String why) { return new EmaFibStrategy.Decision(EmaFibStrategy.State.NONE, side, i >= 0 && i < s.n ? s.at[i] : null, null, 0, 0, 0, 0, null, List.of(), why); }

    /* ---------- which rule is in use ---------- */
    static boolean cross(String rule) { return !EmaFibStrategy.ID.equals(rule); }
    static String name(String rule) { return cross(rule) ? NAME : EmaFibStrategy.NAME; }
    static String version(String rule) { return cross(rule) ? VERSION : EmaFibStrategy.VERSION; }
    static EmaFibStrategy.Decision look(String rule, Series s, int i, int side, CommodityConfig k, CommoditySpec spec) { return cross(rule) ? look(s, i, side, k, spec) : EmaFibStrategy.look(s, i, side, k, spec); }
    static List<Check> fillChecks(String rule, EmaFibStrategy.Decision d, double entry, double target, CommodityConfig k) { return cross(rule) ? fillChecks(d, entry, k) : EmaFibStrategy.fillChecks(d, entry, target, k); }
}
