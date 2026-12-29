package com.marketai.flow;

import com.marketai.audit.Ohlcv;

import java.util.*;

/**
 * Buy and sell zones ("order blocks"): the last candle against the move before a sharp break-out of the last seven candles. Price often reacts when it comes back there.
 * A zone exists only from the finished candle that proves the break-out, so nothing here looks into the future. The author of the idea's program tested it on 218 stocks over
 * three months: a return to a zone alone did not earn more than the costs. So a zone is a place to look, never a reason to trade by itself. Pure.
 */
public final class Zones {
    private Zones() {}

    /** buy = a buy zone below price. age and touched count from the candle that proved it. quality 0-100 lists what the test found to matter. */
    public record Zone(boolean buy, double low, double high, int age, double impulse, boolean touched, double widthAtr, int quality, List<String> notes) {
        /** Points from price to the near edge: 0 inside the zone. */
        public double distance(double price) { return price < low ? low - price : price > high ? price - high : 0; }
        /** Price is on the side where the zone still means something. */
        public boolean valid(double price) { return buy ? price >= low : price <= high; }
    }

    static final double IMPULSE = 1.8, MAX_WIDTH = 2.5;
    static final int BACK = 14, LATE = 14 * 60 + 30;

    static double averageRange(List<Ohlcv> b, int end) {
        int from = Math.max(0, end - BACK); double s = 0;
        for (int i = from; i < end; i++) s += Math.max(0, b.get(i).high() - b.get(i).low());
        double avg = end > from ? s / (end - from) : 0;
        return avg > 0 ? avg : Math.max(1e-6, Math.abs(b.get(Math.min(end, b.size() - 1)).close()) * 0.0005);
    }

    /** Every zone of today that is still alive, best first. bars: finished candles of today (3 minutes), oldest first. vwap may be null. */
    public static List<Zone> find(List<Ohlcv> bars, double price, Double vwap, int minuteOfDay) {
        int n = bars.size(); var all = new ArrayList<Zone>(); var out = new ArrayList<Zone>();
        if (n < 8) return out;
        double atr = averageRange(bars, n);
        for (int i = 3; i < n - 1; i++) {
            var c = bars.get(i); if (c.close() == c.open()) continue;
            boolean buy = c.close() < c.open(); double range = averageRange(bars, i), hi = -1e18, lo = 1e18;
            for (int k = Math.max(0, i - 6); k <= i; k++) { hi = Math.max(hi, bars.get(k).high()); lo = Math.min(lo, bars.get(k).low()); }
            int born = -1; double far = c.close();
            for (int k = i + 1; k <= Math.min(i + 3, n - 1) && born < 0; k++) {
                far = buy ? Math.max(far, bars.get(k).close()) : Math.min(far, bars.get(k).close());
                double move = buy ? far - c.low() : c.high() - far;
                if ((buy ? far > hi : far < lo) && move >= IMPULSE * range) born = k;
            }
            if (born < 0) continue;
            boolean touched = false, broken = false, inside = false; int visits = 0;
            for (int k = born + 1; k < n; k++) {
                var x = bars.get(k);
                boolean hit=x.low()<=c.high()&&x.high()>=c.low();
                if(hit&&!inside)visits++; inside=hit; if(hit)touched=true;
                if (buy ? x.close() < c.low() : x.close() > c.high()) broken = true;
            }
            double width = (c.high() - c.low()) / atr;
            if (broken || width >= MAX_WIDTH || visits>=4 || n-1-born>=60) continue;
            double impulse = (buy ? far - c.low() : c.high() - far) / range;
            var notes = new ArrayList<String>(); int q = 100, age = n - 1 - born;
            if (width < 0.5) { q -= 10; notes.add("thin"); } else if (width >= 1.5) { q -= 10; notes.add("wide"); }
            if (age >= 60) { q -= 25; notes.add("old"); } else if (age >= 30) { q -= 10; notes.add("getting old"); }
            if (impulse >= 8) { q -= 35; notes.add("came from an extreme move"); } else if (impulse >= 5) { q -= 20; notes.add("came from a very sharp move"); }
            if (vwap != null && price > 0 && (buy ? price <= vwap : price >= vwap)) { q -= 15; notes.add("against the average price"); }
            if (minuteOfDay >= LATE) { q -= 15; notes.add("late in the day"); }
            if (touched) { q -= 5*visits; notes.add("tested "+visits+" times"); }
            var z = new Zone(buy, c.low(), c.high(), age, impulse, touched, width, Math.max(0, q), List.copyOf(notes));
            if (!z.valid(price)) continue;
            all.add(z);
        }
        all.sort(Comparator.comparingInt((Zone z) -> -z.quality()).thenComparingInt(Zone::age));
        for (var z : all) if (out.stream().noneMatch(o -> o.buy() == z.buy() && o.low() <= z.high() && o.high() >= z.low())) out.add(z); // of zones that overlap, the best one stays
        out.sort(Comparator.comparingDouble((Zone z) -> z.distance(price)).thenComparing(z -> -z.quality()));
        return out;
    }

    /** The nearest zone of one kind no further away than max points, or null. */
    public static Zone nearest(List<Zone> all, boolean buy, double price, double max) {
        for (var z : all) if (z.buy() == buy && z.distance(price) <= max) return z;
        return null;
    }
}
