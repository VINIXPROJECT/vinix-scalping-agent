package com.marketai.commodity;

import com.marketai.audit.Ohlcv;

import java.time.Instant;
import java.util.*;

/**
 * Everything the strategies read, worked out once for a list of finished candles: EMA 9, 20, 21 and 50, the day's VWAP, ADX, how big candles are against the last 200, the slope of the EMA,
 * how often price crossed it, the opening range and the turning points. Value i uses candles 0 to i only. mirror() is the same market upside down, so a sell is exactly a buy in the mirror.
 */
public final class Tech {
    static final int WARM = 60, PIVOT = 3, LEVELS = 120;
    final Series s; final int n, frame; final double[] e9, e20, e21, e50, vwap, adx, atrPct, slope, orHigh, orLow; final int[] crosses, first; final boolean[] top, low;
    private final int orMinutes; private Tech mirror;

    Tech(List<Ohlcv> bars, int frame, int orMinutes) { this(bars, frame, orMinutes, 50); }
    /** period = the long average, 50 unless a test asks for another. */
    Tech(List<Ohlcv> bars, int frame, int orMinutes, int period) { this(new Series(bars, period), frame, orMinutes); }
    private Tech(Series s, int frame, int orMinutes) {
        this.s = s; this.frame = frame; this.orMinutes = orMinutes; n = s.n; e9 = Series.ema(s.c, 9); e20 = Series.ema(s.c, 20); e21 = Series.ema(s.c, 21); e50 = s.ema;
        vwap = new double[n]; adx = adx(s.h, s.l, s.c, 14); atrPct = new double[n]; slope = new double[n]; orHigh = new double[n]; orLow = new double[n]; crosses = new int[n]; first = new int[n]; top = new boolean[n]; low = new boolean[n];
        double pv = 0, v = 0, hi = 0, lo = 0; long day = Long.MIN_VALUE;
        for (int i = 0; i < n; i++) {
            long d = day(s.at[i]); boolean fresh = d != day; if (fresh) { day = d; pv = v = 0; hi = -1e18; lo = 1e18; } first[i] = fresh ? i : first[i - 1];
            pv += (s.h[i] + s.l[i] + s.c[i]) / 3 * s.v[i]; v += s.v[i]; vwap[i] = v > 0 ? pv / v : Double.NaN;
            long since = (s.at[i].getEpochSecond() - s.at[first[i]].getEpochSecond()) / 60; if (since < orMinutes) { hi = Math.max(hi, s.h[i]); lo = Math.min(lo, s.l[i]); orHigh[i] = orLow[i] = Double.NaN; } else { orHigh[i] = hi; orLow[i] = lo; }
            slope[i] = i >= 5 && s.atr[i] > 0 ? (e50[i] - e50[i - 5]) / (5 * s.atr[i]) : Double.NaN;
            double below = 0; int seen = 0; for (int j = Math.max(0, i - 199); j <= i; j++) if (Double.isFinite(s.atr[j])) { seen++; double x = s.atr[j] - s.atr[i]; below += Math.abs(x) < 1e-9 * s.atr[i] ? 0.5 : x < 0 ? 1 : 0; } atrPct[i] = seen < 60 ? Double.NaN : 100.0 * below / seen;
            int x = 0; for (int j = Math.max(1, i - 39); j <= i; j++) if (Double.isFinite(e50[j - 1]) && (s.c[j] > e50[j]) != (s.c[j - 1] > e50[j - 1])) x++; crosses[i] = x;
        }
        for (int j = PIVOT; j + PIVOT < n; j++) { boolean a = true, b = true; for (int q = j - PIVOT; q <= j + PIVOT; q++) { if (q != j && s.h[q] >= s.h[j]) a = false; if (q != j && s.l[q] <= s.l[j]) b = false; } top[j] = a; low[j] = b; }
    }
    synchronized Tech mirror() { if (mirror == null) { mirror = new Tech(s.mirror(), frame, orMinutes); mirror.mirror = this; } return mirror; }
    Tech of(int side) { return side > 0 ? this : mirror(); }
    static long day(Instant t) { return Math.floorDiv(t.getEpochSecond() + 19_800, 86_400L); }
    Instant end(int i) { return s.at[i].plusSeconds(60L * frame); }

    /** The candle that made the nearest known top above this price, or -1. A turning point counts only when the three candles after it are finished. */
    int resistance(int i, double price) { int b = -1; for (int j = i - PIVOT; j >= Math.max(0, i - LEVELS); j--) if (top[j] && s.h[j] > price && (b < 0 || s.h[j] < s.h[b])) b = j; return b; }
    /** The nearest known bottom below this price, or -1. */
    int support(int i, double price) { int b = -1; for (int j = i - PIVOT; j >= Math.max(0, i - LEVELS); j--) if (low[j] && s.l[j] < price && (b < 0 || s.l[j] > s.l[b])) b = j; return b; }
    double lowest(int from, int to) { double x = 1e18; for (int j = Math.max(0, from); j <= to; j++) x = Math.min(x, s.l[j]); return x; }
    double highest(int from, int to) { double x = -1e18; for (int j = Math.max(0, from); j <= to; j++) x = Math.max(x, s.h[j]); return x; }
    /** The last candle that was finished at this moment, or -1. */
    int at(Instant t) { int a = 0, b = n - 1, r = -1; while (a <= b) { int m = (a + b) >>> 1; if (!end(m).isAfter(t)) { r = m; a = m + 1; } else b = m - 1; } return r; }
    /** +1, -1 or 0: which way the bigger candles point. */
    int trend(Instant t) { int i = at(t); if (i < 25) return 0; double a = s.atr[i], d = e20[i] - e20[i - 3]; return !(a > 0) ? 0 : s.c[i] > e20[i] && d > 0.05 * a ? 1 : s.c[i] < e20[i] && d < -0.05 * a ? -1 : 0; }

    static double[] adx(double[] h, double[] l, double[] c, int p) {
        int n = c.length; var out = new double[n]; Arrays.fill(out, Double.NaN); double tr = 0, up = 0, dn = 0, dx = 0; int m = 0;
        for (int i = 1; i < n; i++) {
            double a = h[i] - h[i - 1], b = l[i - 1] - l[i], x = a > b && a > 0 ? a : 0, y = b > a && b > 0 ? b : 0, r = Math.max(h[i], c[i - 1]) - Math.min(l[i], c[i - 1]);
            if (i <= p) { tr += r; up += x; dn += y; } else { tr += r - tr / p; up += x - up / p; dn += y - dn / p; }
            if (i < p) continue; double u = tr > 0 ? up / tr : 0, d = tr > 0 ? dn / tr : 0, v = u + d > 0 ? 100 * Math.abs(u - d) / (u + d) : 0; m++;
            if (m <= p) { dx += v; if (m == p) out[i] = dx / p; } else out[i] = (out[i - 1] * (p - 1) + v) / p;
        }
        return out;
    }
    /** Bigger candles from smaller ones, starting at whole multiples of the clock. A candle with a missing part is kept: a mini contract can go minutes without a trade. */
    static List<Ohlcv> bigger(List<Ohlcv> bars, int minutes) {
        var out = new ArrayList<Ohlcv>(); long size = minutes * 60L;
        for (var b : bars) {
            var from = Instant.ofEpochSecond(Math.floorDiv(b.time().getEpochSecond() + 19_800, size) * size - 19_800); var p = out.isEmpty() ? null : out.get(out.size() - 1);
            if (p == null || !p.time().equals(from)) out.add(new Ohlcv(from, b.open(), b.high(), b.low(), b.close(), b.volume(), b.oi())); else out.set(out.size() - 1, new Ohlcv(from, p.open(), Math.max(p.high(), b.high()), Math.min(p.low(), b.low()), b.close(), p.volume() + b.volume(), b.oi()));
        }
        return out;
    }
}
