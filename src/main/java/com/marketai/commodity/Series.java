package com.marketai.commodity;

import com.marketai.audit.Ohlcv;

import java.time.Instant;
import java.util.List;

/**
 * Finished candles with the numbers the rules need, worked out once.
 * mirror() turns the picture upside down, so one set of rules serves both buying (as it is) and selling (mirrored).
 */
public final class Series {
    public final Instant[] at; public final double[] o, h, l, c, v, oi, ema, atr, rsi, vol;
    public final int n; private Series mirror;

    public Series(List<Ohlcv> bars, int period) {
        n = bars.size(); at = new Instant[n]; o = new double[n]; h = new double[n]; l = new double[n]; c = new double[n]; v = new double[n]; oi = new double[n];
        for (int i = 0; i < n; i++) { var b = bars.get(i); at[i] = b.time(); o[i] = b.open(); h[i] = b.high(); l[i] = b.low(); c[i] = b.close(); v[i] = b.volume(); oi[i] = b.oi(); }
        ema = ema(c, period); atr = atr(h, l, c, 14); rsi = rsi(c, 14); vol = before(v, 20);
    }
    private Series(Series s) {
        n = s.n; at = s.at; v = s.v; oi = s.oi; atr = s.atr; vol = s.vol; o = flip(s.o); h = flip(s.l); l = flip(s.h); c = flip(s.c); ema = flip(s.ema);
        rsi = new double[n]; for (int i = 0; i < n; i++) rsi[i] = 100 - s.rsi[i]; mirror = s;
    }
    public synchronized Series mirror() { if (mirror == null) mirror = new Series(this); return mirror; }
    private static double[] flip(double[] a) { var r = new double[a.length]; for (int i = 0; i < a.length; i++) r[i] = -a[i]; return r; }

    /** Starts from the simple average of the first candles; not a number before that. */
    static double[] ema(double[] c, int p) {
        var e = new double[c.length]; double sum = 0, k = 2.0 / (p + 1);
        for (int i = 0; i < c.length; i++) { if (i < p) { sum += c[i]; e[i] = i == p - 1 ? sum / p : Double.NaN; } else e[i] = c[i] * k + e[i - 1] * (1 - k); }
        return e;
    }
    static double[] atr(double[] h, double[] l, double[] c, int p) {
        var a = new double[c.length]; double sum = 0;
        for (int i = 0; i < c.length; i++) {
            double t = i == 0 ? h[i] - l[i] : Math.max(h[i], c[i - 1]) - Math.min(l[i], c[i - 1]);
            if (i < p) { sum += t; a[i] = i == p - 1 ? sum / p : Double.NaN; } else a[i] = (a[i - 1] * (p - 1) + t) / p;
        }
        return a;
    }
    static double[] rsi(double[] c, int p) {
        var r = new double[c.length]; double g = 0, d = 0;
        for (int i = 0; i < c.length; i++) {
            if (i == 0) { r[i] = Double.NaN; continue; }
            double x = c[i] - c[i - 1], up = Math.max(0, x), dn = Math.max(0, -x);
            if (i <= p) { g += up / p; d += dn / p; } else { g = (g * (p - 1) + up) / p; d = (d * (p - 1) + dn) / p; }
            r[i] = i < p ? Double.NaN : g + d == 0 ? 50 : 100 * g / (g + d);
        }
        return r;
    }
    /** Average of the 20 candles before this one. */
    static double[] before(double[] v, int p) { var a = new double[v.length]; double s = 0; for (int i = 0; i < v.length; i++) { a[i] = i < p ? Double.NaN : s / p; s += v[i]; if (i >= p) s -= v[i - p]; } return a; }

    /** Size of this candle's volume against the 20 before it; not a number when unknown. */
    public double volumeRatio(int i) { return vol[i] > 0 ? v[i] / vol[i] : Double.NaN; }
    /** Is the usual candle bigger than normal? Now against the middle value of the last 100 candles. */
    public double atrRatio(int i) {
        int from = Math.max(0, i - 100); var a = java.util.Arrays.stream(atr, from, i + 1).filter(Double::isFinite).sorted().toArray();
        return a.length < 20 || a[a.length / 2] <= 0 ? Double.NaN : atr[i] / a[a.length / 2];
    }
    public double range(int i) { return Math.max(h[i], c[i - 1]) - Math.min(l[i], c[i - 1]); }
}
