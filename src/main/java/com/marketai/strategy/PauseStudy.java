package com.marketai.strategy;

import com.marketai.audit.Candles;
import com.marketai.audit.Ohlcv;

import java.time.Instant;
import java.util.*;

/** The numbers behind the pause-day study: where past results came from, and a short digest of each underlying's daily candles. */
public final class PauseStudy {
    private PauseStudy() { }

    /** One bucket of past rule signals: how many, how many won, and the average result in R (1R = the risk to the stop). */
    public record Row(String dimension, String bucket, int trades, int wins, double winRatePct, double avgR, double totalR) {}

    public static final int MIN_BUCKET = 3, MIN_HEADLINE = 5;

    /** Past closed rule signals grouped by rule, underlying, direction and hour of the suggestion. Buckets under 3 signals are left out. */
    public static List<Row> evidence(List<ShadowTracker.Shadow> trades) {
        var by = new LinkedHashMap<String, LinkedHashMap<String, double[]>>();
        for (String d : List.of("Rule", "Underlying", "Direction", "Hour")) by.put(d, new LinkedHashMap<>());
        for (var s : trades) {
            add(by.get("Rule"), s.strategy == null || s.strategy.isBlank() ? "Breakout option" : s.strategy, s.r);
            add(by.get("Underlying"), s.underlyingSymbol == null ? "?" : s.underlyingSymbol, s.r);
            add(by.get("Direction"), "CE".equals(s.direction) ? "Up (calls or shares)" : "Down (puts)", s.r);
            if (s.created != null) {
                int h = Candles.minuteOfDay(s.created) / 60;
                add(by.get("Hour"), String.format(Locale.ROOT, "%02d:00 to %02d:00", h, h + 1), s.r);
            }
        }
        var out = new ArrayList<Row>();
        by.forEach((dim, m) -> {
            var rows = new ArrayList<Row>();
            m.forEach((b, a) -> { if (a[0] >= MIN_BUCKET) rows.add(new Row(dim, b, (int) a[0], (int) a[1], 100.0 * a[1] / a[0], a[2] / a[0], a[2])); });
            if (dim.equals("Hour")) rows.sort(Comparator.comparing(Row::bucket));
            else rows.sort(Comparator.comparingDouble(Row::avgR).reversed());
            out.addAll(rows);
        });
        return out;
    }

    private static void add(Map<String, double[]> m, String bucket, double r) {
        var a = m.computeIfAbsent(bucket, k -> new double[3]);
        a[0]++;
        if (r > 0) a[1]++;
        a[2] += r;
    }

    /** One plain sentence on the best and worst bucket that has at least 5 signals, or a note that there is too little data. */
    public static String headline(List<Row> rows) {
        Row best = null, worst = null;
        for (var r : rows) {
            if (r.trades() < MIN_HEADLINE) continue;
            if (best == null || r.avgR() > best.avgR()) best = r;
            if (worst == null || r.avgR() < worst.avgR()) worst = r;
        }
        if (best == null) return "Too few past signals to say where results come from (a bucket needs at least " + MIN_HEADLINE + ").";
        return String.format(Locale.ROOT, "Best: %s %s, %+.2fR per signal over %d. Worst: %s %s, %+.2fR over %d.",
                best.dimension().toLowerCase(Locale.ROOT), best.bucket(), best.avgR(), best.trades(),
                worst.dimension().toLowerCase(Locale.ROOT), worst.bucket(), worst.avgR(), worst.trades());
    }

    /** A compact picture of one underlying from its daily candles (oldest first), or null when there are fewer than 6 sessions. */
    public static Map<String, Object> digest(String symbol, List<Ohlcv> daily) {
        if (daily == null || daily.size() < 6) return null;
        int n = daily.size();
        var last = daily.get(n - 1);
        double c = last.close();
        if (!(c > 0)) return null;
        double c1 = daily.get(n - 2).close(), c5 = daily.get(n - 6).close();
        double rangeSum = 0;
        for (var b : daily.subList(n - 5, n)) rangeSum += (b.high() - b.low()) / c * 100;
        int from = Math.max(0, n - 20);
        double hi = -1e18, lo = 1e18;
        for (var b : daily.subList(from, n)) { hi = Math.max(hi, b.high()); lo = Math.min(lo, b.low()); }
        double ema20 = Candles.ema(Candles.closes(daily.subList(from, n)), Math.min(20, n - from));
        var m = new LinkedHashMap<String, Object>();
        m.put("symbol", symbol);
        m.put("lastClose", r2(c));
        m.put("change1dPct", r2((c - c1) / c1 * 100));
        m.put("change5dPct", r2((c - c5) / c5 * 100));
        m.put("avgDailyRange5dPct", r2(rangeSum / 5));
        m.put("positionIn20dRangePct", hi > lo ? r2((c - lo) / (hi - lo) * 100) : 50.0);
        m.put("vsDaily20Average", c > ema20 ? "above" : "below");
        var closes = Candles.closes(daily);
        double e9 = Candles.ema(closes, Math.min(9, n)), e20 = Candles.ema(closes, Math.min(20, n)), e50 = Candles.ema(closes, Math.min(50, n));
        m.put("ema9", r2(e9)); m.put("ema20", r2(e20));
        if (n >= 50) m.put("ema50", r2(e50));
        m.put("dailyTrend", c > e20 && e9 > e20 && (n < 50 || e20 > e50) ? "up (price above EMA20, EMA9 above EMA20" + (n >= 50 ? ", EMA20 above EMA50)" : ")")
                : c < e20 && e9 < e20 && (n < 50 || e20 < e50) ? "down (price below EMA20, EMA9 below EMA20" + (n >= 50 ? ", EMA20 below EMA50)" : ")") : "mixed");
        if (n >= 15) {
            m.put("rsi14", r2(rsi(closes, 14)));
            double tr = 0;
            for (int i = n - 14; i < n; i++) {
                var b = daily.get(i); double pc = daily.get(i - 1).close();
                tr += Math.max(b.high() - b.low(), Math.max(Math.abs(b.high() - pc), Math.abs(b.low() - pc)));
            }
            m.put("atr14Pct", r2(tr / 14 / c * 100));
            double gaps = 0; int g = 0;
            for (int i = Math.max(1, n - 10); i < n; i++) { gaps += Math.abs(daily.get(i).open() - daily.get(i - 1).close()) / daily.get(i - 1).close() * 100; g++; }
            m.put("avgGap10dPct", r2(gaps / g));
        }
        return m;
    }

    /** Wilder RSI over the last {@code period} changes (closes oldest first). */
    static double rsi(List<Double> c, int period) {
        double up = 0, down = 0;
        for (int i = c.size() - period; i < c.size(); i++) {
            double d = c.get(i) - c.get(i - 1);
            if (d > 0) up += d; else down -= d;
        }
        if (down == 0) return up == 0 ? 50 : 100;
        return 100 - 100 / (1 + up / down);
    }

    /** India VIX in plain words: level, recent change, where it sits in its own history, and a rough regime. Null with fewer than 6 sessions. */
    public static Map<String, Object> vix(List<Ohlcv> daily) {
        if (daily == null || daily.size() < 6) return null;
        int n = daily.size();
        double v = daily.get(n - 1).close(), v1 = daily.get(n - 2).close(), v5 = daily.get(n - 6).close();
        if (!(v > 0) || !(v1 > 0) || !(v5 > 0)) return null;
        int from = Math.max(0, n - 120), below = 0;
        for (var b : daily.subList(from, n)) if (b.close() <= v) below++;
        var m = new LinkedHashMap<String, Object>();
        m.put("level", r2(v));
        m.put("change1dPct", r2((v - v1) / v1 * 100));
        m.put("change5dPct", r2((v - v5) / v5 * 100));
        m.put("percentileInLast" + (n - from) + "Sessions", Math.round(100.0 * below / (n - from)));
        m.put("regime", v < 13 ? "low (cheap options, small moves)" : v < 18 ? "normal" : v < 23 ? "elevated (wide swings, expensive options)" : "high (fear, very wide swings)");
        m.put("direction", v > v5 * 1.05 ? "rising" : v < v5 * 0.95 ? "falling" : "flat");
        return m;
    }

    /** The rule families and reference checks the project already runs, so the AI talks about them by name. */
    public static final List<String> TOOLBOX = List.of(
            "Opening-range breakout (first 15 minutes high or low, with a buffer)",
            "Scalp rules: EMA 9 and EMA 20 trend with VWAP and RSI, relative volume",
            "More setups: VWAP pullback, bounce after a fall, gap and trend variants (" + StrategyFinder.GRID.size() + " tested variants in the strategy finder)",
            "Audit checks: India VIX level, trend agreement, spread, liquidity, event days, ban list, room to the next support or resistance",
            "Support and resistance levels (Target 1 and Target 2)",
            "Option choice by delta, open interest and spread; spreads for expensive options");

    private static double r2(double v) { return Math.round(v * 100) / 100.0; }

    /** For the dashboard: when this was last written. */
    public static String ago(Instant at, Instant now) {
        if (at == null) return "never";
        long min = Math.max(0, java.time.Duration.between(at, now).toMinutes());
        return min < 60 ? min + " min ago" : min / 60 + " h ago";
    }
}
