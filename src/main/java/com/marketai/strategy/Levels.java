package com.marketai.strategy;

import com.marketai.audit.Candles;
import com.marketai.audit.Ohlcv;

import java.time.LocalDate;
import java.time.format.TextStyle;
import java.util.*;

/**
 * Support and resistance on the underlying, and the two profit levels of a trade.
 *
 * Levels come from: yesterday's high, low and close; daily swing highs and lows (a candle whose high is above the two
 * candles on each side, or whose low is below them); today's high and low; today's 5-minute swing points; and round numbers.
 * Levels closer together than a small tolerance are merged and the stronger one is kept.
 *
 * plan() looks for the nearest level between the entry and the rule's target. Target 2 is always the rule's own target.
 * Target 1 is just before that level, or 1R from the entry when nothing is in the way (or the level is too close to use).
 * Target 1 is advice for taking part of the profit; the automatic exit still closes everything at the final target,
 * the stop or the time exit.
 */
public final class Levels {
    private Levels() {}

    /** rank: 1 strongest (yesterday's high/low) ... 4 weakest (round number). */
    public record Level(double price, String kind, String label, int rank) {}

    /** blocker = the nearest real level (rank 1-3) before Target 2, or null; blockerShare = how far along the way to Target 2 it sits. */
    public record Targets(double target1, String why1, double target2, String why2, Level blocker, double blockerShare, String note) {
        /** One line for the suggestion card and the alert. */
        public String text() {
            return String.format(Locale.ROOT, "LEVELS: Target 1 %.2f (%s), Target 2 %.2f (%s). %s. Book part at Target 1 if you like; the automatic exit closes everything at Target 2, the stop or the time exit.",
                    target1, why1, target2, why2, note);
        }
    }

    // ------------------------------------------------------------------ finding levels
    /**
     * five = completed 5-minute candles (all days, oldest first); dailyBeforeToday = completed daily candles.
     * atr = normal 5-minute range, used to merge levels that are nearly the same.
     */
    public static List<Level> find(List<Ohlcv> five, List<Ohlcv> dailyBeforeToday, LocalDate today, double atr) {
        var out = new ArrayList<Level>();
        int n = dailyBeforeToday.size();
        if (n > 0) {
            Ohlcv pd = dailyBeforeToday.get(n - 1);
            out.add(new Level(pd.high(), "PDH", "previous-day high", 1));
            out.add(new Level(pd.low(), "PDL", "previous-day low", 1));
            out.add(new Level(pd.close(), "PDC", "previous close", 3));
        }
        int from = Math.max(0, n - 40);
        for (int i = from + 2; i < n - 2; i++) {
            Ohlcv c = dailyBeforeToday.get(i);
            boolean hi = true, lo = true;
            for (int k = -2; k <= 2; k++) {
                if (k == 0) continue;
                Ohlcv o = dailyBeforeToday.get(i + k);
                if (o.high() >= c.high()) hi = false;
                if (o.low() <= c.low()) lo = false;
            }
            String d = dayLabel(c);
            if (hi) out.add(new Level(c.high(), "SWING_HIGH", "daily swing high of " + d, 2));
            if (lo) out.add(new Level(c.low(), "SWING_LOW", "daily swing low of " + d, 2));
        }
        var t5 = Candles.forDay(five, today);
        if (!t5.isEmpty()) {
            double hi = -1e18, lo = 1e18;
            for (var b : t5) { hi = Math.max(hi, b.high()); lo = Math.min(lo, b.low()); }
            out.add(new Level(hi, "DAY_HIGH", "today's high", 2));
            out.add(new Level(lo, "DAY_LOW", "today's low", 2));
            for (int i = 2; i < t5.size() - 2; i++) {
                Ohlcv c = t5.get(i);
                boolean h = true, l = true;
                for (int k = -2; k <= 2; k++) {
                    if (k == 0) continue;
                    Ohlcv o = t5.get(i + k);
                    if (o.high() >= c.high()) h = false;
                    if (o.low() <= c.low()) l = false;
                }
                if (h) out.add(new Level(c.high(), "SWING_HIGH_5M", "5-minute swing high", 3));
                if (l) out.add(new Level(c.low(), "SWING_LOW_5M", "5-minute swing low", 3));
            }
        }
        return dedupe(out, atr);
    }

    private static String dayLabel(Ohlcv c) {
        var d = c.time().atZone(Candles.IST).toLocalDate();
        return d.getDayOfMonth() + " " + d.getMonth().getDisplayName(TextStyle.SHORT, Locale.ENGLISH);
    }

    /** Round numbers between two prices, at a step of about 0.5% of the price (1, 2 or 5 times a power of ten). */
    public static List<Level> roundLevels(double a, double b) {
        var out = new ArrayList<Level>();
        double lo = Math.min(a, b), hi = Math.max(a, b);
        double step = roundStep(Math.max(a, b));
        if (!(step > 0)) return out;
        for (double p = Math.ceil(lo / step) * step; p <= hi + 1e-9 && out.size() < 20; p += step)
            out.add(new Level(p, "ROUND", "round number " + trim(p), 4));
        return out;
    }

    /** Largest of 1, 2, 5 x 10^k that is not above 0.5% of the price (1 for tiny prices). */
    public static double roundStep(double price) {
        if (!(price > 0)) return 0;
        double base = price * 0.005;
        if (base < 1) return 1;
        double m = Math.pow(10, Math.floor(Math.log10(base)));
        double step = m;
        for (double k : new double[]{1, 2, 5}) if (k * m <= base) step = k * m;
        return step;
    }

    static String trim(double p) { return p == Math.rint(p) ? String.valueOf((long) p) : String.format(Locale.ROOT, "%.2f", p); }

    /** Merge levels within a small tolerance; keep the strongest (lowest rank) of each cluster. */
    static List<Level> dedupe(List<Level> in, double atr) {
        var all = new ArrayList<>(in);
        all.sort(Comparator.comparingDouble(Level::price));
        var out = new ArrayList<Level>();
        for (var l : all) {
            double tol = Math.max(0.15 * Math.max(atr, 0), l.price() * 0.0003);
            if (!out.isEmpty() && l.price() - out.get(out.size() - 1).price() < tol) {
                if (l.rank() < out.get(out.size() - 1).rank()) out.set(out.size() - 1, l);
            } else out.add(l);
        }
        return out;
    }

    /** The nearest levels on each side of the price, for the AI: perSide above and perSide below. */
    public static List<Map<String, Object>> nearest(List<Level> levels, double price, int perSide) {
        var above = new ArrayList<Level>();
        var below = new ArrayList<Level>();
        for (var l : levels) if (l.price() > price) above.add(l); else if (l.price() < price) below.add(l);
        above.sort(Comparator.comparingDouble(Level::price));
        below.sort(Comparator.comparingDouble(Level::price).reversed());
        var out = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < Math.min(perSide, above.size()); i++) out.add(row("above", above.get(i)));
        for (int i = 0; i < Math.min(perSide, below.size()); i++) out.add(row("below", below.get(i)));
        return out;
    }

    private static Map<String, Object> row(String side, Level l) {
        var m = new LinkedHashMap<String, Object>();
        m.put("side", side); m.put("price", Math.round(l.price() * 100) / 100.0); m.put("what", l.label());
        return m;
    }

    // ------------------------------------------------------------------ the two targets
    /** up = long (calls, shares). entry/stop/ruleTarget are underlying prices. Returns null when the levels are not usable. */
    public static Targets plan(boolean up, double entry, double stop, double ruleTarget, List<Level> levels, double atr) {
        double risk = Math.abs(entry - stop), reach = Math.abs(ruleTarget - entry);
        boolean sane = risk > 0 && reach > 0 && (up ? stop < entry && entry < ruleTarget : ruleTarget < entry && entry < stop);
        if (!sane) return null;
        var all = new ArrayList<>(levels);
        all.addAll(roundLevels(entry, ruleTarget));
        all = new ArrayList<>(dedupe(all, atr));
        Level any = null, strong = null; // nearest level of any kind; nearest real level (rank 1-3)
        double anyDist = 0, strongDist = 0;
        for (var l : all) {
            double d = up ? l.price() - entry : entry - l.price();
            if (!(d > 0.25 * risk && d < reach - 0.1 * risk)) continue;
            if (any == null || d < anyDist) { any = l; anyDist = d; }
            if (l.rank() <= 3 && (strong == null || d < strongDist)) { strong = l; strongDist = d; }
        }
        // Target 1 follows the nearest real level; a round number shapes it only when no real level is in the way.
        Level near = strong != null ? strong : any;
        double nearDist = strong != null ? strongDist : anyDist;
        double buffer = 0.1 * Math.max(atr, 0);
        double dir = up ? 1 : -1;
        double t1;
        String why1;
        if (near != null && nearDist - buffer >= 0.5 * risk) {
            t1 = near.price() - dir * buffer;
            why1 = "just before " + near.label() + " " + fmt(near.price());
        } else if (near != null) {
            t1 = entry + dir * Math.min(risk, reach / 2);
            why1 = String.format(Locale.ROOT, "1R: %s %s is only %.1fR away", near.label(), fmt(near.price()), nearDist / risk);
        } else if (reach >= 1.2 * risk) {
            t1 = entry + dir * risk;
            why1 = "1R, no level in the way";
        } else {
            t1 = entry + dir * reach / 2;
            why1 = "half way, no level in the way";
        }
        if (Math.abs(ruleTarget - t1) < 0.2 * risk) t1 = entry + dir * reach / 2; // keep the two targets apart
        double share = strong == null ? Double.NaN : strongDist / reach;
        String note = strong == null
                ? "Room: no support or resistance between the entry and Target 2"
                : String.format(Locale.ROOT, "Room: %s %s is %.0f%% of the way to Target 2", strong.label(), fmt(strong.price()), share * 100);
        return new Targets(t1, why1, ruleTarget, "setup target", strong, share, note);
    }

    private static String fmt(double p) { return String.format(Locale.ROOT, "%.2f", p); }
}
