package com.marketai.strategy;

import com.marketai.paper.LotSizing;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Locale;

/**
 * Turns an underlying signal plus a chosen option into exact premium levels and quantity.
 * Premium stop = ask - |delta| x (underlying risk) x stopBuffer  (a backup level for the broker; the real
 * exit is the underlying level). Premium target = ask + |delta| x (underlying reward).
 * Quantity comes from the premium stop distance, within available risk and capital (LotSizing).
 */
public final class TradePlanner {
    private TradePlanner() {}

    public record Plan(boolean ok, String reason, String optionKey, OrbSetup.Dir dir, double entry, double premiumStop,
                       double premiumTarget, int quantity, int lots, double delta, double underlyingEntry,
                       double underlyingStop, double underlyingTarget, double riskPoints, Instant timeStop) {}

    private static double floorTick(double v, double tick) { return Math.floor(v / tick + 1e-9) * tick; }

    /**
     * NSE cash-segment tick size by price band (NSE circular CMTR67133, Apr 2025). Within 5% below a band's upper
     * edge the next band's (coarser) tick is used: bands are set from the previous month's close, and a coarser
     * tick is always a multiple of the finer one, so stop orders stay valid either way.
     */
    public static double shareTick(double price) {
        double[] edge = {250, 1000, 5000, 10000, 20000};
        double[] tick = {0.01, 0.05, 0.10, 0.50, 1.00, 5.00};
        int i = 0;
        while (i < edge.length && price >= edge[i]) i++;
        if (i < edge.length && price >= edge[i] * 0.95) i++;
        return tick[i];
    }

    /**
     * Buying shares (intraday) on the stock's own signal: the stop and target ARE the signal's levels.
     * Quantity = risk available / (ask - stop), within the risk capital (no leverage assumed).
     */
    public static Plan planShares(OrbSetup.Signal s, String key, double ask, double tick, double capital, double availableRisk,
                                  int timeStopMinutes, int squareOffMinute, Instant now) {
        double t = tick > 0 ? tick : 0.05;
        double entry = ask;
        double stop = Math.round(floorTick(s.stop(), t) * 100) / 100.0;
        double target = Math.round(floorTick(s.target(), t) * 100) / 100.0;
        Instant timeStop = timeStop(now, timeStopMinutes, squareOffMinute);
        if (!(stop > 0) || stop >= entry || target <= entry)
            return new Plan(false, String.format(Locale.ROOT, "Price %.2f already outside the setup's levels", entry), key, s.dir(), entry, stop, target, 0, 0, 1,
                    s.entryRef(), s.stop(), s.target(), s.riskPts(), timeStop);
        int qty = LotSizing.quantity(entry, stop, 1, capital, availableRisk);
        if (qty < 1)
            return new Plan(false, String.format(Locale.ROOT, "One share risks INR %.2f or costs more than the capital; only INR %.0f of risk available", entry - stop, availableRisk),
                    key, s.dir(), entry, stop, target, 0, 0, 1, s.entryRef(), s.stop(), s.target(), s.riskPts(), timeStop);
        return new Plan(true, "Ready", key, s.dir(), entry, stop, target, qty, qty, 1, s.entryRef(), s.stop(), s.target(), s.riskPts(), timeStop);
    }

    private static Instant timeStop(Instant now, int timeStopMinutes, int squareOffMinute) {
        Instant squareOff = LocalDate.ofInstant(now, com.marketai.audit.Candles.IST).atTime(squareOffMinute / 60, squareOffMinute % 60)
                .atZone(com.marketai.audit.Candles.IST).toInstant();
        Instant ts = now.plusSeconds(60L * timeStopMinutes);
        return ts.isAfter(squareOff) ? squareOff : ts;
    }

    public static Plan plan(OrbSetup.Signal s, OptionPicker.Candidate c, double tick, double capital, double availableRisk,
                            double stopBuffer, int timeStopMinutes, int squareOffMinute, Instant now) {
        double t = tick > 0 ? tick : 0.05;
        double d = Math.abs(c.delta());
        double entry = c.ask();
        double stop = Math.round(floorTick(entry - d * s.riskPts() * stopBuffer, t) * 100) / 100.0;
        double rewardPts = Math.abs(s.target() - s.entryRef());
        double target = Math.round(floorTick(entry + d * rewardPts, t) * 100) / 100.0;
        Instant squareOff = LocalDate.ofInstant(now, com.marketai.audit.Candles.IST).atTime(squareOffMinute / 60, squareOffMinute % 60)
                .atZone(com.marketai.audit.Candles.IST).toInstant();
        Instant timeStop = now.plusSeconds(60L * timeStopMinutes);
        if (timeStop.isAfter(squareOff)) timeStop = squareOff;
        if (!(stop > 0) || stop >= entry)
            return new Plan(false, String.format(Locale.ROOT, "Option premium %.2f too low for a %.1f-point stop", entry, s.riskPts()),
                    c.key(), s.dir(), entry, stop, target, 0, 0, d, s.entryRef(), s.stop(), s.target(), s.riskPts(), timeStop);
        int qty = LotSizing.quantity(entry, stop, c.lotSize(), capital, availableRisk);
        if (qty < 1)
            return new Plan(false, (entry - stop) * c.lotSize() > availableRisk + 1e-8 || !(entry * c.lotSize() > capital)
                    ? String.format(Locale.ROOT, "One lot risks INR %.0f; only INR %.0f of risk available", (entry - stop) * c.lotSize(), availableRisk)
                    : String.format(Locale.ROOT, "One lot costs INR %.0f; only INR %.0f of capital available", entry * c.lotSize(), capital), c.key(), s.dir(), entry, stop, target, 0, 0, d,
                    s.entryRef(), s.stop(), s.target(), s.riskPts(), timeStop);
        return new Plan(true, "Ready", c.key(), s.dir(), entry, stop, target, qty, qty / c.lotSize(), d,
                s.entryRef(), s.stop(), s.target(), s.riskPts(), timeStop);
    }
}
