package com.marketai.commodity;

import java.time.Instant;
import java.util.*;

/**
 * The first commodity strategy, kept for comparison (commodity.strategy: ema-fib): 50 EMA cross (and, for a sell, the retest), checked against Fibonacci levels, the candle, momentum and volume.
 * It reads finished candles only and knows nothing about orders, money or paper trading, so the live desk, the history test and a later real-money phase all use the same rules.
 */
public final class EmaFibStrategy {
    public static final String ID = "ema-fib", NAME = "50 EMA with Fibonacci", VERSION = "commodity-v2";
    public enum State { NONE, WAIT, REFUSED, READY }

    /** crossAt names the signal: one cross can give one trade only. */
    public record Decision(State state, int side, Instant at, Instant crossAt, double price, double stop, double target, double atr, Fibonacci fib, List<Check> checks, String text) {
        public boolean ready() { return state == State.READY; }
        public String word() { return side > 0 ? "Buy" : "Sell"; }
    }
    private EmaFibStrategy() { }

    static int warmUp(CommodityConfig k) { return k.ema * 2 + 20; }

    public static Decision look(Series s, int i, int side, CommodityConfig k, CommoditySpec spec) {
        if (i < warmUp(k) || i >= s.n) return none(side, null, "Not enough candles yet");
        var m = side > 0 ? s : s.mirror(); double atr = m.atr[i], price = s.c[i], e = m.ema[i];
        if (!Double.isFinite(e) || !(atr > 0)) return none(side, s.at[i], "The averages are not ready yet");
        String over = side > 0 ? "above" : "below", under = side > 0 ? "below" : "above";
        if (m.c[i] <= e) return none(side, s.at[i], "Price is " + under + " the 50 EMA. A " + (side > 0 ? "buy" : "sell") + " needs a cross to " + over + " it.");
        int x = i; while (x > 0 && !(m.c[x - 1] <= m.ema[x - 1])) x--;
        if (x < k.ema) return none(side, s.at[i], "The last cross is too old");
        int age = i - x; boolean needRetest = side > 0 ? k.longRetest : k.shortRetest; Instant crossAt = s.at[x];
        if (age > (needRetest ? k.retestMaxBars : k.confirmBars - 1)) return none(side, s.at[i], "Price crossed " + over + " the 50 EMA " + age + " candles ago: too late to follow. Waiting for a new cross.");

        /* the retest: first away from the line, then back to it, without closing on the wrong side */
        int back = -1; boolean away = false;
        for (int j = x; j <= i; j++) { if (away && m.l[j] <= m.ema[j] + k.retestAtr * atr) back = j; if (m.h[j] - m.ema[j] >= k.awayAtr * atr) away = true; }
        if (needRetest && back < 0) return new Decision(State.WAIT, side, s.at[i], crossAt, price, 0, 0, atr, null, List.of(), "Price crossed " + over + " the 50 EMA. " + (away ? "Waiting for it to come back and test the line." : "It must first move away from the line, then come back and test it."));
        if (needRetest && i - back > k.confirmBars - 1) return new Decision(State.WAIT, side, s.at[i], crossAt, price, 0, 0, atr, null, List.of(), "The last test of the 50 EMA is over. Waiting for the next one.");

        var checks = new ArrayList<Check>();
        int other = 0; for (int j = x - k.sideBars; j < x; j++) if (m.c[j] <= m.ema[j]) other++;
        checks.add(Check.of("50 EMA cross", other * 3 >= k.sideBars * 2, other * 3 >= k.sideBars * 2 ? "Closed " + over + " the line " + (age == 0 ? "on this candle" : age + " candles ago") : "Price keeps crossing the line, so this cross says little"));
        checks.add(!needRetest ? Check.of("Retest", true, "Not needed for a " + (side > 0 ? "buy" : "sell")) : Check.of("Retest", true, "Came back to the line and stayed " + over + " it"));

        double range = m.h[i] - m.l[i], body = range > 0 ? (m.c[i] - m.o[i]) / range : 0, at = range > 0 ? (m.c[i] - m.l[i]) / range : 0;
        boolean candle = body >= k.minBody && at >= k.minCloseAt;
        checks.add(Check.of("Candle", candle, candle ? "Strong " + (side > 0 ? "rising" : "falling") + " candle" + (needRetest ? ", the line held" : "") : "The candle does not show clear " + (side > 0 ? "buying" : "selling")));
        double stretch = (m.c[i] - e) / atr;
        checks.add(Check.of("Not too far gone", stretch <= k.maxStretchAtr, String.format(Locale.ROOT, "%.1f normal candles from the line (limit %.1f)", stretch, k.maxStretchAtr)));

        boolean speed = m.rsi[i] >= k.minRsi && m.c[i] > m.c[i - 3];
        checks.add(Check.of("Momentum", speed, "RSI " + Math.round(s.rsi[i]) + (speed ? ", moving the right way" : side > 0 ? ", needs " + Math.round(k.minRsi) + " or more and a higher price than 3 candles ago" : ", needs " + Math.round(100 - k.minRsi) + " or less and a lower price than 3 candles ago")));
        double vr = s.volumeRatio(i);
        checks.add(!Double.isFinite(vr) ? Check.unknown("Volume", "Volume is not known") : Check.of("Volume", vr >= k.minVolume && s.vol[i] >= k.minLots,
                s.vol[i] < k.minLots ? "Too few trades in this contract" : String.format(Locale.ROOT, "%.1f times the usual (needs %.1f)", vr, k.minVolume)));

        var fib = Fibonacci.read(m, i, k.fibBars, side);
        boolean big = fib != null && fib.size() >= k.minLegAtr * atr, zone = big && fib.depth() >= k.fibMin - k.fibTolerance && fib.depth() <= k.fibMax + k.fibTolerance;
        checks.add(!big ? Check.of("Fibonacci", false, "No clear earlier move to measure from")
                : Check.of("Fibonacci", zone, String.format(Locale.ROOT, "Gave back %.0f%% of the last %s", fib.depth() * 100, side > 0 ? "rise" : "fall") + (zone ? "" : String.format(Locale.ROOT, "; needs %.0f%% to %.0f%%", k.fibMin * 100, k.fibMax * 100))));

        /* the stop: behind the last low (or high), behind the line, and behind a Fibonacci level when one is close */
        double stop = suggestStop(m, i, side, k, spec, fib), risk = side * (price - stop);
        boolean okStop = risk > 0 && risk <= k.maxStopAtr * atr + spec.tick();
        checks.add(Check.of("Stop", okStop, okStop ? "Behind the last " + (side > 0 ? "low" : "high") + String.format(Locale.ROOT, ", %.1f normal candles away", risk / atr) : "The stop would be too far away"));
        double target = target(price, stop, side, k, spec);
        boolean room = big && side * (fib.extension(k.maxExtension) - target) >= 0;
        checks.add(!big ? Check.of("Room to the target", false, "Cannot be judged without an earlier move") : Check.of("Room to the target", room,
                String.format(Locale.ROOT, "%.0f times the risk is %s the %.1f%% Fibonacci level", k.targetR, room ? "inside" : "beyond", k.maxExtension * 100)));

        var bad = checks.stream().filter(c -> !c.passed()).toList();
        return new Decision(bad.isEmpty() ? State.READY : State.REFUSED, side, s.at[i], crossAt, price, stop, target, atr, fib, List.copyOf(checks),
                bad.isEmpty() ? "All signal checks passed" : bad.stream().map(c -> c.name() + ": " + c.text()).reduce((a, b) -> a + ". " + b).orElse(""));
    }

    /** m = the candles as this side sees them. The answer is a real price on a tick. */
    static double suggestStop(Series m, int i, int side, CommodityConfig k, CommoditySpec spec, Fibonacci fib) {
        double atr = m.atr[i], gap = k.bufferAtr * atr, low = m.l[i];
        for (int j = Math.max(0, i - k.structureBars + 1); j <= i; j++) low = Math.min(low, m.l[j]);
        double stop = low - gap; if (m.ema[i] < m.c[i]) stop = Math.min(stop, m.ema[i] - gap);
        if (fib != null) { double best = Double.NEGATIVE_INFINITY; for (double x : Fibonacci.BACK) { double y = side * fib.level(x); if (y <= stop + gap && y >= stop - 0.5 * atr && y > best) best = y; } if (Double.isFinite(best)) stop = Math.min(stop, best - gap); }
        stop = Math.min(stop, m.c[i] - k.minStopAtr * atr);
        return side > 0 ? spec.down(stop) : spec.up(-stop);
    }
    /** Rounded away from the entry, so the reward is never less than asked for. */
    static List<Check> fillChecks(Decision d, double entry, double target, CommodityConfig k) {
        double risk = d.side() * (entry - d.stop());
        return List.of(Check.of("Fill stop distance", risk >= k.minStopAtr * d.atr() && risk <= k.maxStopAtr * d.atr(), "Stop distance after fill"),
                Check.of("Fill target room", d.fib() != null && d.side() * (d.fib().extension(k.maxExtension) - target) >= 0, "Fibonacci extension after fill"),
                Check.of("Fill movement", Math.abs(entry - d.price()) <= 0.5 * d.atr(), "Maximum half ATR from signal"));
    }
    static double target(double entry, double stop, int side, CommodityConfig k, CommoditySpec spec) { double t = entry + k.targetR * (entry - stop); return side > 0 ? spec.up(t) : spec.down(t); }

    private static Decision none(int side, Instant at, String why) { return new Decision(State.NONE, side, at, null, 0, 0, 0, 0, null, List.of(), why); }
}
