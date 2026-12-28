package com.marketai.signal;

import com.marketai.audit.Ohlcv;

import java.time.Instant;
import java.util.*;

/**
 * EMA 5, 13, 26, 50 and 200 and the moments one crosses another. Finished candles only: a cross that appears and disappears inside a candle is never seen.
 * An average needs one and a half times its own length in candles before it is trusted; until then it is unknown, not zero. Pure.
 */
public final class EmaCross {
    private EmaCross() {}

    public static final int[] PERIODS = {5, 13, 26, 50, 200};
    /** The pairs that are watched: neighbours, and 50 against 200 (golden and death cross). */
    public static final int[][] PAIRS = {{5, 13}, {13, 26}, {26, 50}, {50, 200}};
    /** The first three pairs give the short-term direction. */
    public static final int SHORT = 3;

    /** at = the start of the candle whose close made the cross. barsAgo 0 = the last finished candle. */
    public record Cross(int fast, int slow, boolean up, Instant at, int barsAgo, double price, double fastValue, double slowValue) {
        public boolean major() { return fast == 50 && slow == 200; }
        public String name() { return major() ? up ? "Golden Cross" : "Death Cross" : "EMA " + fast + " crossed " + (up ? "above" : "below") + " EMA " + slow; }
    }
    /** values: null = not enough candles. above: is the fast one above the slow one now (null = unknown). last: the newest cross of each pair, newest first. */
    public record State(Instant at, double price, Map<Integer, Double> values, Map<String, Boolean> above, List<Cross> last) {
        public Boolean isAbove(int fast, int slow) { return above.get(fast + "/" + slow); }
        /** How many of the SHORT short pairs are known at all, and how many point this way. A missing pair is never counted as agreeing. */
        public int known() { int n = 0; for (int i = 0; i < SHORT; i++) if (above.get(PAIRS[i][0] + "/" + PAIRS[i][1]) != null) n++; return n; }
        public int agreeing(boolean up) { int n = 0; for (int i = 0; i < SHORT; i++) { Boolean b = above.get(PAIRS[i][0] + "/" + PAIRS[i][1]); if (b != null && b == up) n++; } return n; }
        public Cross fresh(int fast, int slow, int withinBars) { return last.stream().filter(c -> c.fast() == fast && c.slow() == slow && c.barsAgo() <= withinBars).findFirst().orElse(null); }
    }

    static int needed(int period) { return (int) Math.ceil(period * 1.5); }

    static double[] ema(List<Ohlcv> b, int n) {
        var out = new double[b.size()]; double a = 2.0 / (n + 1), e = 0;
        for (int i = 0; i < out.length; i++) { e = i == 0 ? b.get(0).close() : a * b.get(i).close() + (1 - a) * e; out[i] = e; }
        return out;
    }

    /** closed: finished candles, oldest first. Null without any. */
    public static State read(List<Ohlcv> closed) {
        int n = closed.size(); if (n == 0) return null;
        var line = new HashMap<Integer, double[]>(); var values = new LinkedHashMap<Integer, Double>();
        for (int p : PERIODS) { line.put(p, ema(closed, p)); values.put(p, n >= needed(p) ? line.get(p)[n - 1] : null); }
        var above = new LinkedHashMap<String, Boolean>(); var last = new ArrayList<Cross>();
        for (var pair : PAIRS) {
            double[] f = line.get(pair[0]), s = line.get(pair[1]); int from = needed(pair[1]) - 1;
            above.put(pair[0] + "/" + pair[1], n - 1 < from || f[n - 1] == s[n - 1] ? null : f[n - 1] > s[n - 1]);
            for (int i = n - 1; i > from; i--) {
                double now = f[i] - s[i]; if (now == 0) continue;
                int j = i - 1; while (j > from && f[j] == s[j]) j--; // exactly equal is on neither side
                double before = f[j] - s[j];
                if (now * before < 0) { last.add(new Cross(pair[0], pair[1], now > 0, closed.get(i).time(), n - 1 - i, closed.get(i).close(), f[i], s[i])); break; }
            }
        }
        last.sort(Comparator.comparing(Cross::at).reversed());
        return new State(closed.get(n - 1).time(), closed.get(n - 1).close(), Collections.unmodifiableMap(values), Collections.unmodifiableMap(above), List.copyOf(last));
    }
}
