package com.marketai.ai;

import com.marketai.audit.Ohlcv;

import java.util.*;

/**
 * Extra facts from today's finished 1-minute candles that only the local (Java) scalper uses: a real dip and turn, which level was broken and by how much,
 * how long the wicks are, and how far a failed poke went. Distances are in normal 1-minute ranges. "Up" facts are for a call, "Down" facts are the mirror image for a put. Pure.
 */
public final class LocalFacts {
    private LocalFacts() {}

    static final int LOOK_BACK = 15, HOLD_BARS = 3;
    static final double MIN_DIP = 0.8;

    /**
     * @param bars   today's finished candles, oldest first
     * @param e9     EMA9 series that ends at the last candle, e21 the same for EMA21
     * @param highs  resistance levels known before the last candle (NaN allowed), lows the support levels
     */
    public static Map<String, Object> of(List<Ohlcv> bars, List<Double> e9, List<Double> e21, double range1, double[] highs, double[] lows) {
        var m = new LinkedHashMap<String, Object>();
        int t = bars.size();
        if (t < 12 || !(range1 > 0)) return m;
        side(m, "Up", bars, e9, e21, range1, highs, 1);
        side(m, "Down", bars, e9, e21, range1, lows, -1);
        var last = bars.get(t - 1);
        double range = last.high() - last.low(), top = Math.max(last.open(), last.close()), bottom = Math.min(last.open(), last.close());
        m.put("upperWick", range > 0 ? r2((last.high() - top) / range) : 0.0);
        m.put("lowerWick", range > 0 ? r2((bottom - last.low()) / range) : 0.0);
        double before = -1e18, beforeLow = 1e18, h6 = -1e18, l6 = 1e18;
        for (int i = 0; i < t - 1; i++) { before = Math.max(before, bars.get(i).high()); beforeLow = Math.min(beforeLow, bars.get(i).low()); }
        for (int i = Math.max(0, t - 6); i < t; i++) { h6 = Math.max(h6, bars.get(i).high()); l6 = Math.min(l6, bars.get(i).low()); }
        m.put("dayHighBefore", r2(before)); m.put("dayLowBefore", r2(beforeLow));
        m.put("high6", r2(h6)); m.put("low6", r2(l6));
        m.put("lastHigh", r2(last.high())); m.put("lastLow", r2(last.low())); m.put("lastClose", r2(last.close()));
        return m;
    }

    /** s = 1 looks at rises, s = -1 at falls (prices are mirrored, so one piece of code serves both). */
    private static void side(Map<String, Object> m, String name, List<Ohlcv> bars, List<Double> e9, List<Double> e21, double range1, double[] levels, int s) {
        int t = bars.size(), off = e9.size() - t;
        // 1. a real dip: a swing extreme, then at least MIN_DIP back towards the averages, then the turn
        int from = Math.max(0, t - LOOK_BACK), swing = from;
        for (int i = from; i < t - 2; i++) if (hi(bars.get(i), s) >= hi(bars.get(swing), s)) swing = i;
        double low = 1e18; int lowAt = -1;
        for (int i = swing + 1; i < t; i++) if (lo(bars.get(i), s) < low) { low = lo(bars.get(i), s); lowAt = i; }
        double dip = lowAt < 0 ? 0 : (hi(bars.get(swing), s) - low) / range1;
        boolean touched = false, broke = false;
        for (int i = swing + 1; i < t; i++) {
            int e = i + off; if (e < 0) continue;
            double near = s * (s > 0 ? Math.max(e9.get(e), e21.get(e)) : Math.min(e9.get(e), e21.get(e)));
            if (lo(bars.get(i), s) <= near + 0.1 * range1) touched = true;
            if (s * bars.get(i).close() < s * e21.get(e) - range1) broke = true;
        }
        var last = bars.get(t - 1); var prev = bars.get(t - 2);
        boolean turned = s * last.close() > hi(prev, s) || s * last.close() > s * last.open() && s * last.close() > s * prev.close() && lowAt >= t - 3;
        int bars2 = t - 1 - swing;
        boolean dipped = dip >= MIN_DIP && bars2 >= 2 && touched && !broke;
        m.put("dip" + name, r2(dip)); m.put("dipped" + name, dipped); m.put("turned" + name, dipped && turned);
        m.put("dipExtreme" + name, lowAt < 0 ? null : r2(s * low)); m.put("swing" + name, r2(s * hi(bars.get(swing), s)));
        // 2. the level broken by one of the last candles and held since
        double best = Double.NaN; int age = -1;
        for (int k = 0; k < HOLD_BARS && t - 2 - k >= 10; k++) {
            var all = new ArrayList<Double>();
            for (double raw : levels) if (!Double.isNaN(raw)) all.add(s * raw);
            for (int n : new int[]{10, 20}) { double x = -1e18; for (int i = Math.max(0, t - 1 - k - n); i < t - 1 - k; i++) x = Math.max(x, hi(bars.get(i), s)); all.add(x); } // the extreme as it was before that candle
            for (double l : all) {
                boolean crossed = s * bars.get(t - 1 - k).close() > l && s * bars.get(t - 2 - k).close() <= l, held = true;
                for (int j = 0; j < k; j++) if (s * bars.get(t - 1 - j).close() <= l) held = false;
                if (crossed && held && (Double.isNaN(best) || l > best)) { best = l; age = k; }
            }
        }
        if (!Double.isNaN(best)) {
            if (age >= 1) { double back = 1e18; for (int j = 0; j < age; j++) back = Math.min(back, lo(bars.get(t - 1 - j), s)); m.put("retest" + name, r2((back - best) / range1)); } // how close price came to the level again since
            m.put("broken" + name, r2(s * best)); m.put("brokenAge" + name, age); m.put("beyond" + name, r2((s * last.close() - best) / range1));
        }
    }

    private static double hi(Ohlcv b, int s) { return s > 0 ? b.high() : -b.low(); }
    private static double lo(Ohlcv b, int s) { return s > 0 ? b.low() : -b.high(); }
    private static double r2(double v) { return Math.round(v * 100) / 100.0; }
}
