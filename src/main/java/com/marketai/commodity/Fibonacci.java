package com.marketai.commodity;

import java.util.*;

/**
 * The last clear move and its Fibonacci levels. For a buy: a rise from "from" to "to", then a dip to "back". For a sell the same upside down.
 * depth = how much of the move was given back (0.5 = half). Prices are real prices, also for a sell.
 */
public record Fibonacci(double from, double to, double back, double depth, int fromBar, int toBar) {
    static final double[] BACK = {0.236, 0.382, 0.5, 0.618, 0.786}, ON = {1.272, 1.618, 2.0, 2.618};

    /** Reads the move in the mirrored or normal candles; null when there is no usable move yet. */
    static Fibonacci read(Series m, int i, int bars, int side) {
        int start = Math.max(0, i - bars), b = -1;
        for (int k = start; k <= i - 2; k++) if (b < 0 || m.h[k] >= m.h[b]) b = k;
        if (b < 1) return null;
        int a = b - 1; for (int k = b - 1; k >= Math.max(0, b - bars); k--) if (m.l[k] < m.l[a]) a = k;
        double low = Double.MAX_VALUE; for (int k = b + 1; k <= i; k++) low = Math.min(low, m.l[k]);
        double leg = m.h[b] - m.l[a]; if (!(leg > 0)) return null;
        return new Fibonacci(side * m.l[a], side * m.h[b], side * low, (m.h[b] - low) / leg, a, b);
    }
    public double size() { return Math.abs(to - from); }
    /** Price where this share of the move is given back. */
    public double level(double share) { return to - share * (to - from); }
    /** Price where the move has grown to this many times its size, counted from its start. */
    public double extension(double times) { return from + times * (to - from); }
    public Map<String, Double> levels() {
        var m = new LinkedHashMap<String, Double>();
        for (double x : BACK) m.put(String.format(Locale.ROOT, "%.1f%%", x * 100), level(x));
        for (double x : ON) m.put(String.format(Locale.ROOT, "%.1f%%", x * 100), extension(x));
        return m;
    }
}
