package com.marketai.signal;

import com.marketai.audit.Ohlcv;

import java.util.*;

/**
 * Price against the volume-weighted average price (VWAP) of the day. It needs candles with traded volume, so an index is read from its future.
 * Above VWAP only calls are looked for, below it only puts. When price keeps crossing VWAP there is no direction and nothing is offered. Pure.
 */
public final class VwapRead {
    private VwapRead() {}

    public enum Kind { BREAKOUT, RECLAIM, RETEST, REJECTION, NONE }
    /**
     * side: 1 above, -1 below, 0 on it. crossings: how often closes changed side in the last 30 candles. slope: how far VWAP moved in 10 candles, in normal candles.
     * kind: what just happened there; stop: the level on the future that proves it wrong (NaN without a setup).
     */
    public record State(double price, double vwap, int side, double distance, int crossings, boolean choppy, double slope, Kind kind, double stop, String text) {}

    static final int WINDOW = 30, MAX_CROSSINGS = 4, SETTLED = 10;
    static final double ON = 0.15;

    static double[] line(List<Ohlcv> b) {
        var out = new double[b.size()]; double pv = 0, v = 0;
        for (int i = 0; i < out.length; i++) { var x = b.get(i); pv += (x.high() + x.low() + x.close()) / 3 * x.volume(); v += x.volume(); out[i] = v > 0 ? pv / v : Double.NaN; }
        return out;
    }

    /** today: finished 1-minute candles of today with volume, oldest first; range1: a normal candle. Null until there are 20 candles or without volume. */
    public static State read(List<Ohlcv> today, double range1) {
        int n = today.size(); if (n < 20 || !(range1 > 0)) return null;
        double[] w = line(today); if (Double.isNaN(w[0]) && Double.isNaN(w[n - 1])) return null;
        int[] on = new int[n]; for (int i = 0; i < n; i++) { double d = (today.get(i).close() - w[i]) / range1; on[i] = Double.isNaN(d) || Math.abs(d) < ON ? 0 : d > 0 ? 1 : -1; }
        int crossings = 0, prev = 0; for (int i = Math.max(0, n - WINDOW); i < n; i++) if (on[i] != 0) { if (prev != 0 && on[i] != prev) crossings++; prev = on[i]; }
        var last = today.get(n - 1); double price = last.close(), vwap = w[n - 1], slope = (vwap - w[Math.max(0, n - 11)]) / range1; int s = on[n - 1];
        boolean choppy = crossings >= MAX_CROSSINGS;
        Kind kind = Kind.NONE; double stop = Double.NaN; String text = s == 0 ? "price is on VWAP" : s > 0 ? "price is above VWAP" : "price is below VWAP";
        if (choppy) text = "price crossed VWAP " + crossings + " times in 30 minutes: no direction";
        else if (s != 0) {
            double range = last.high() - last.low(), body = range > 0 ? Math.abs(last.close() - last.open()) / range : 0, end = range > 0 ? (s > 0 ? last.close() - last.low() : last.high() - last.close()) / range : 0;
            boolean strong = s * (last.close() - last.open()) > 0 && body >= 0.4 && end >= 0.6;
            int away = 0; for (int i = n - 1; i >= 0 && on[i] != -s; i--) away++; // candles since price was last on the other side
            int other = 0, mine = 0; for (int i = Math.max(0, n - away - 15); i < n - away; i++) { if (on[i] == -s) other++; else if (on[i] == s) mine++; }
            double touch = Double.POSITIVE_INFINITY, extreme = s > 0 ? Double.POSITIVE_INFINITY : Double.NEGATIVE_INFINITY;
            for (int i = Math.max(0, n - 3); i < n; i++) touch = Math.min(touch, s > 0 ? today.get(i).low() - w[i] : w[i] - today.get(i).high());
            for (int i = Math.max(0, n - 5); i < n; i++) extreme = s > 0 ? Math.min(extreme, today.get(i).low()) : Math.max(extreme, today.get(i).high());
            if (away <= 2 && n > away && strong) { kind = other >= SETTLED ? Kind.BREAKOUT : mine >= other ? Kind.RECLAIM : Kind.NONE; }
            else if (away >= 5 && strong && touch <= 0.3 * range1) kind = away <= 25 && other >= SETTLED - 2 ? Kind.RETEST : away >= SETTLED ? Kind.REJECTION : Kind.NONE;
            if (kind != Kind.NONE) {
                double level = s > 0 ? Math.min(vwap - 0.5 * range1, extreme - 0.15 * range1) : Math.max(vwap + 0.5 * range1, extreme + 0.15 * range1);
                stop = level;
                text = switch (kind) {
                    case BREAKOUT -> s > 0 ? "price broke above VWAP after staying below it" : "price broke below VWAP after staying above it";
                    case RECLAIM -> s > 0 ? "price dipped below VWAP and took it back" : "price rose above VWAP and lost it again";
                    case RETEST -> s > 0 ? "price came back to VWAP after the break and held above it" : "price came back to VWAP after the break and stayed below it";
                    default -> s > 0 ? "price fell to VWAP and buyers held it" : "price rose to VWAP and was turned away";
                };
            }
        }
        return new State(price, vwap, s, (price - vwap) / range1, crossings, choppy, slope, kind, stop, text);
    }
}
