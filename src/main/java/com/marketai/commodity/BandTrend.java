package com.marketai.commodity;

import com.marketai.audit.Ohlcv;

import java.time.Instant;
import java.util.*;

/**
 * The rules of Natural Gas Mini-2 (NATURALGASMINI only, 2-hour candles, paper only). Pure: the same candles always give the same answer.
 * Bollinger Bands 100 and 2, Supertrend 2 and ATR 10. Every value i uses candles 0 to i only, and only finished candles are given.
 *
 * Buy when either
 *   A. band bounce: the candle's low touched the lower band, and it closed green and back above the lower band, or
 *   B. Supertrend turned green on this candle, and the candle closed above the Supertrend line.
 * Sell when all three: the candle's high touched the upper band, it closed red and back below the upper band, and it closed below a red Supertrend.
 * A buy ends when price touches the upper band or a candle closes below the Supertrend. A sell ends when price touches the lower band or a candle closes above the Supertrend.
 * A band-bounce buy starts below a red Supertrend, so its Supertrend exit only counts once a candle has closed above the line; until then it ends when a candle closes below the low of the touch candle.
 */
public final class BandTrend {
    public static final String ID = "ng2-band-supertrend", NAME = "Natural Gas Mini-2: Bollinger Bands and Supertrend, 2-hour candles", VERSION = "ng2-v1";
    public static final int FRAME = 120, BB = 100, ATR = 10; public static final double MULT = 2, FACTOR = 2;
    public static final String BAND = "Band bounce", TREND = "Supertrend turned green", SELL = "Upper band, red candle, below red Supertrend";

    /** The indicators, worked out once. dir = +1 when the Supertrend is green, -1 when red, 0 before it is ready. */
    public static final class Lines {
        public final int n; public final Instant[] at; public final double[] o, h, l, c, mid, upper, lower, st; public final int[] dir;
        public Lines(List<Ohlcv> bars) {
            n = bars.size(); at = new Instant[n]; o = new double[n]; h = new double[n]; l = new double[n]; c = new double[n]; mid = new double[n]; upper = new double[n]; lower = new double[n]; st = new double[n]; dir = new int[n];
            for (int i = 0; i < n; i++) { var b = bars.get(i); at[i] = b.time(); o[i] = b.open(); h[i] = b.high(); l[i] = b.low(); c[i] = b.close(); }
            for (int i = 0; i < n; i++) {
                if (i < BB - 1) { mid[i] = upper[i] = lower[i] = Double.NaN; continue; }
                double sum = 0; for (int j = i - BB + 1; j <= i; j++) sum += c[j]; double m = sum / BB, sq = 0; for (int j = i - BB + 1; j <= i; j++) sq += (c[j] - m) * (c[j] - m);
                double sd = Math.sqrt(sq / BB); mid[i] = m; upper[i] = m + MULT * sd; lower[i] = m - MULT * sd; // the spread of all 100 closes, as charts show it
            }
            var atr = Series.atr(h, l, c, ATR); double up = Double.NaN, dn = Double.NaN; int d = 0;
            for (int i = 0; i < n; i++) {
                if (!Double.isFinite(atr[i])) { st[i] = Double.NaN; continue; }
                double hl2 = (h[i] + l[i]) / 2, u = hl2 - FACTOR * atr[i], w = hl2 + FACTOR * atr[i];
                if (d == 0) { up = u; dn = w; d = -1; st[i] = dn; dir[i] = d; continue; } // the first value is red, as on the charts
                double nu = c[i - 1] > up ? Math.max(u, up) : u, nd = c[i - 1] < dn ? Math.min(w, dn) : w;
                if (d < 0 && c[i] > nd) d = 1; else if (d > 0 && c[i] < nu) d = -1; // a close beyond this candle's line turns it, as on the charts
                up = nu; dn = nd; st[i] = d > 0 ? up : dn; dir[i] = d;
            }
        }
        public boolean ready(int i) { return i >= 1 && i < n && Double.isFinite(upper[i]) && Double.isFinite(st[i]) && dir[i - 1] != 0; }
    }

    public record Check(String name, boolean ok, String text) { }
    /** What candle i says. why = the rule that fired, or null. stop = the line a band buy must not close below. */
    public record Signal(int side, String why, double stop, List<Check> checks, String text) { boolean fired() { return why != null; } }

    private BandTrend() { }

    public static Signal buy(Lines x, int i) {
        if (!x.ready(i)) return new Signal(1, null, 0, List.of(), "Needs " + BB + " finished 2-hour candles first");
        boolean touch = x.l[i] <= x.lower[i], green = x.c[i] > x.o[i], back = x.c[i] > x.lower[i], turned = x.dir[i] > 0 && x.dir[i - 1] < 0, above = x.c[i] > x.st[i];
        var a = List.of(new Check("Touched the lower band", touch, f(x.l[i]) + " low against the band at " + f(x.lower[i])), new Check("Green candle back above the band", green && back, green ? "Closed at " + f(x.c[i]) : "The candle closed red"));
        var b = List.of(new Check("Supertrend turned green", turned, x.dir[i] > 0 ? turned ? "On this candle" : "It was already green" : "It is red"), new Check("Closed above the Supertrend", above, f(x.c[i]) + " against " + f(x.st[i])));
        var all = new ArrayList<Check>(); all.addAll(a); all.addAll(b);
        if (touch && green && back) return new Signal(1, BAND, x.l[i], all, "Buy: " + BAND.toLowerCase(Locale.ROOT));
        if (turned && above) return new Signal(1, TREND, x.st[i], all, "Buy: " + TREND.toLowerCase(Locale.ROOT));
        return new Signal(1, null, 0, all, "No buy: neither a band bounce nor a turn of the Supertrend to green");
    }

    public static Signal sell(Lines x, int i) {
        if (!x.ready(i)) return new Signal(-1, null, 0, List.of(), "Needs " + BB + " finished 2-hour candles first");
        boolean touch = x.h[i] >= x.upper[i], red = x.c[i] < x.o[i] && x.c[i] < x.upper[i], below = x.dir[i] < 0 && x.c[i] < x.st[i];
        var all = List.of(new Check("Touched the upper band", touch, f(x.h[i]) + " high against the band at " + f(x.upper[i])), new Check("Bearish reversal", red, red ? "Closed red, back below the band" : "No red candle back below the band"),
                new Check("Closed below a red Supertrend", below, x.dir[i] < 0 ? f(x.c[i]) + " against " + f(x.st[i]) : "The Supertrend is green"));
        return touch && red && below ? new Signal(-1, SELL, x.st[i], all, "Sell: all three conditions") : new Signal(-1, null, 0, all, "No sell: all three conditions are needed");
    }

    /** An open position as the rules see it. armed = the Supertrend exit counts. */
    public static final class Position { public int side; public String why; public double entry, floor; public boolean armed; public Instant openedAt; }

    /** After finished candle i of an open position: the reason to exit at its close, or null. Touches of the band are looked at first, as they happen before the close. */
    public static String afterCandle(Position p, Lines x, int i) {
        if (!x.ready(i)) return null;
        if (p.side > 0) {
            if (x.h[i] >= x.upper[i]) return "Touched the upper band";
            if (p.armed && x.c[i] < x.st[i]) return "Closed below the Supertrend";
            if (!p.armed && x.c[i] < p.floor) return "Closed below the low of the touch candle";
            if (!p.armed && x.c[i] > x.st[i]) p.armed = true; // from the next candle on, a close below the line ends it
            return null;
        }
        if (x.l[i] <= x.lower[i]) return "Touched the lower band";
        return x.c[i] > x.st[i] ? "Closed above the Supertrend" : null;
    }
    /** The exit price when a band was touched inside the candle: the band itself, or the open when the candle opened beyond it. */
    static double touchPrice(Position p, Lines x, int i) { return p.side > 0 ? Math.max(x.o[i], x.upper[i]) : Math.min(x.o[i], x.lower[i]); }
    /** A live price that touches the band of the last finished candle. */
    public static String live(Position p, Lines x, int last, double price) {
        if (!x.ready(last) || !(price > 0)) return null; return p.side > 0 ? price >= x.upper[last] ? "Touched the upper band" : null : price <= x.lower[last] ? "Touched the lower band" : null;
    }
    static Position open(Signal s, double entry, Instant at) { var p = new Position(); p.side = s.side(); p.why = s.why(); p.entry = entry; p.floor = s.stop(); p.armed = !BAND.equals(s.why()); p.openedAt = at; return p; }

    /** The rules over past candles: one position at a time, in at the close of the signal candle, out at the band or at the close that ends it. Prices only; costs are added by the caller. */
    public record Past(int side, String why, Instant in, double entry, Instant out, double exit, String reason) { }
    public static List<Past> history(Lines x) {
        var out = new ArrayList<Past>(); Position p = null; int from = -1;
        for (int i = 0; i < x.n; i++) {
            if (p != null && i > from) {
                String r = afterCandle(p, x, i); if (r != null) { double exit = r.startsWith("Touched") ? touchPrice(p, x, i) : x.c[i]; out.add(new Past(p.side, p.why, p.openedAt, p.entry, x.at[i], exit, r)); p = null; }
            }
            if (p == null) { var b = buy(x, i); var s = b.fired() ? b : sell(x, i); if (s.fired()) { p = open(s, x.c[i], x.at[i]); from = i; } }
        }
        if (p != null) out.add(new Past(p.side, p.why, p.openedAt, p.entry, null, x.c[x.n - 1], "Still open"));
        return out;
    }
    private static String f(double v) { return Double.isFinite(v) ? String.format(Locale.ROOT, "%.2f", v) : "not ready"; }
}
