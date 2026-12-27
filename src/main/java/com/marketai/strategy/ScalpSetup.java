package com.marketai.strategy;

import com.marketai.audit.Candles;
import com.marketai.audit.Ohlcv;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Long-only 1-minute momentum scalp on the UNDERLYING (index or stock), shared by live signals and the backtester.
 * Used for buying calls and buying shares, so it only ever signals UP (Dir.CE).
 *
 * Signal on the last COMPLETED 1-minute candle, between startMinute and latestEntryMinute:
 *  1. Fresh breakout: it closes above the highest high of the previous breakoutBars candles, and the candle
 *     before it had not closed above that level.
 *  2. Trend: 1-minute EMA(fast) above EMA(slow).
 *  3. Value: close above today's VWAP (indices have no volume, so the plain average of typical prices is used),
 *     but not more than maxExtensionAtr x the 1-minute ATR above it (no chasing a stretched move).
 *  4. Participation (stocks only): breakout candle volume at least minVolumeRatio x the average of the
 *     previous 20 candles.
 * Stop = the lowest low of the breakout candle and the candles it broke out of, minus 0.1 ATR; the risk must be
 * between minStopAtr and maxStopAtr x the 1-minute ATR (wider: no trade; narrower: widened).
 * Target = entry + targetR x risk. The time stop is set by the caller (short: minutes, not hours).
 */
public final class ScalpSetup {
    private ScalpSetup() {}

    public record Params(int startMinute, int latestEntryMinute, int emaFast, int emaSlow, int breakoutBars, int atrBars,
                         double minStopAtr, double maxStopAtr, double targetR, double maxExtensionAtr,
                         double minVolumeRatio, int validSeconds) {
        public static Params defaults() {
            return new Params(9 * 60 + 25, 14 * 60 + 45, 9, 21, 5, 14, 0.8, 2.5, 1.5, 3.0, 1.5, 120);
        }
    }

    /**
     * Optional extra filters, tried by the strategy finder: trend5m = the 5-minute EMA9 must also be above EMA20;
     * skipFrom..skipTo = no new scalps in that window (minutes of day, e.g. 690..810 = 11:30-13:30); 0..0 = none.
     */
    public record Filters(boolean trend5m, int skipFrom, int skipTo) {
        public static Filters none() { return new Filters(false, 0, 0); }
    }

    /**
     * The revised scalp (v2), kept apart from the original so a history test can compare them:
     *  - maxExtEma: how far above the 1-minute slow EMA the close may be, in 1-minute ranges. It replaces the "stretched above VWAP"
     *    limit, because the session VWAP lags far behind on a trend day and blocked every later entry in a rising market.
     *  - minCloseShare: the breakout candle must close in the top part of its own range (0.65 = top 35%), so weak, wicky breakouts that
     *    fail within minutes are skipped.
     *  - minRangeAtr: the breakout candle must be at least this many normal 1-minute ranges tall (a real push, not a drift).
     * 0 switches a check off, so {@link #none()} gives the original rule exactly.
     */
    public record Extra(double maxExtEma, double minCloseShare, double minRangeAtr) {
        public static Extra none() { return new Extra(0, 0, 0); }
        public static Extra revised() { return new Extra(3.0, 0.65, 0.8); }
        public boolean on() { return maxExtEma > 0 || minCloseShare > 0 || minRangeAtr > 0; }
    }

    private static String f(String fmt, Object... a) { return String.format(Locale.ROOT, fmt, a); }

    /** Session VWAP; for candles without volume (indices) the plain average of typical prices. */
    public static double sessionVwap(List<Ohlcv> today) {
        double v = Candles.vwap(today);
        if (!Double.isNaN(v)) return v;
        double s = 0;
        for (Ohlcv b : today) s += (b.high() + b.low() + b.close()) / 3.0;
        return today.isEmpty() ? Double.NaN : s / today.size();
    }

    /**
     * @param minutes 1-minute candles of the underlying, ascending; today plus at least part of the previous
     *                session (for the EMAs). Candles not yet completed at {@code now} are ignored.
     */
    public static OrbSetup.Signal evaluate(List<Ohlcv> minutes, Instant now, Params p) {
        return evaluate(minutes, now, p, Filters.none());
    }

    public static OrbSetup.Signal evaluate(List<Ohlcv> minutes, Instant now, Params p, Filters x) {
        return evaluate(minutes, now, p, x, Extra.none());
    }

    public static OrbSetup.Signal evaluate(List<Ohlcv> minutes, Instant now, Params p, Filters x, Extra extra) {
        LocalDate today = Candles.day(now);
        var done = new ArrayList<Ohlcv>(minutes.size());
        for (Ohlcv b : minutes) if (!b.time().plusSeconds(60).isAfter(now)) done.add(b);
        var todayBars = Candles.forDay(done, today);
        double spot = todayBars.isEmpty() ? Double.NaN : todayBars.get(todayBars.size() - 1).close();
        if (!Candles.isSession(now)) return OrbSetup.Signal.idle("Market closed", spot, 0, 0, 0);
        int nowMin = Candles.minuteOfDay(now);
        if (nowMin < p.startMinute()) return OrbSetup.Signal.idle("Scalping starts at " + OrbSetup.hhmm(p.startMinute()) + " (opening noise)", spot, 0, 0, 0);
        if (todayBars.size() < p.breakoutBars() + 2) return OrbSetup.Signal.idle("Waiting for " + (p.breakoutBars() + 2) + " one-minute candles today", spot, 0, 0, 0);
        if (done.size() < p.emaSlow() + 10) return OrbSetup.Signal.idle("Not enough 1-minute history", spot, 0, 0, 0);

        int n = done.size();
        Ohlcv last = done.get(n - 1);
        if (!Candles.day(last.time()).equals(today)) return OrbSetup.Signal.idle("No completed candle today yet", spot, 0, 0, 0);
        if (Candles.minuteOfDay(last.time()) + 1 > p.latestEntryMinute())
            return OrbSetup.Signal.idle("After " + OrbSetup.hhmm(p.latestEntryMinute()) + ": no new scalps", spot, 0, 0, 0);

        int lastMin = Candles.minuteOfDay(last.time());
        if (x.skipTo() > x.skipFrom() && lastMin >= x.skipFrom() && lastMin < x.skipTo())
            return OrbSetup.Signal.idle("No scalps " + OrbSetup.hhmm(x.skipFrom()) + "-" + OrbSetup.hhmm(x.skipTo()) + " (quiet midday)", spot, 0, 0, 0);

        double atr = Candles.averageRange(done.subList(Math.max(0, n - 1 - p.atrBars()), n - 1), p.atrBars());
        if (!(atr > 0)) return OrbSetup.Signal.idle("1-minute range is zero", spot, 0, 0, 0);

        int t = todayBars.size();
        var window = todayBars.subList(t - 1 - p.breakoutBars(), t - 1);
        double level = -Double.MAX_VALUE, low = last.low();
        for (Ohlcv b : window) { level = Math.max(level, b.high()); low = Math.min(low, b.low()); }
        double prevClose = todayBars.get(t - 2).close();
        double vwap = sessionVwap(todayBars);

        var closes = Candles.closes(done.subList(Math.max(0, n - 120), n));
        double ef = Candles.ema(closes, p.emaFast()), es = Candles.ema(closes, p.emaSlow());

        boolean breakout = last.close() > level && prevClose <= level;
        if (!breakout) {
            String where = last.close() > level ? "Above the recent high (move already started)" : f("Below the %d-minute high %.2f", p.breakoutBars(), level);
            return OrbSetup.Signal.idle(where, spot, level, vwap, atr);
        }
        if (x.trend5m()) {
            var five = Candles.aggregate(done, 5, now);
            var c5 = Candles.closes(five.subList(Math.max(0, five.size() - 60), five.size()));
            if (c5.size() < 20) return OrbSetup.Signal.idle(f("Broke %.2f, but there are only %d five-minute candles: too few to know the trend", level, c5.size()), spot, level, vwap, atr);
            if (Candles.ema(c5, 9) <= Candles.ema(c5, 20))
                return OrbSetup.Signal.idle(f("Broke %.2f, but the 5-minute trend is not up", level), spot, level, vwap, atr);
        }
        if (ef <= es) return OrbSetup.Signal.idle(f("Broke %.2f, but the 1-minute trend is down (EMA%d below EMA%d)", level, p.emaFast(), p.emaSlow()), spot, level, vwap, atr);
        if (!(last.close() > vwap)) return OrbSetup.Signal.idle(f("Broke %.2f, but price is below VWAP %.2f", level, vwap), spot, level, vwap, atr);
        if (extra.maxExtEma() <= 0 && last.close() - vwap > p.maxExtensionAtr() * atr)
            return OrbSetup.Signal.idle(f("Broke %.2f, but price is %.1fx the 1-minute range above VWAP (stretched)", level, (last.close() - vwap) / atr), spot, level, vwap, atr);

        if (extra.maxExtEma() > 0 && last.close() - es > extra.maxExtEma() * atr)
            return OrbSetup.Signal.idle(f("Broke %.2f, but price is %.1fx the 1-minute range above its EMA%d (stretched)", level, (last.close() - es) / atr, p.emaSlow()), spot, level, vwap, atr);
        double candleRange = last.high() - last.low();
        if (extra.minRangeAtr() > 0 && candleRange < extra.minRangeAtr() * atr)
            return OrbSetup.Signal.idle(f("Broke %.2f, but the breakout candle is small (%.1fx the normal range, need %.1fx)", level, candleRange / atr, extra.minRangeAtr()), spot, level, vwap, atr);
        if (extra.minCloseShare() > 0 && (candleRange <= 0 || (last.close() - last.low()) / candleRange < extra.minCloseShare()))
            return OrbSetup.Signal.idle(f("Broke %.2f, but the candle closed weak (not in the top %.0f%% of its range)", level, (1 - extra.minCloseShare()) * 100), spot, level, vwap, atr);

        double volRatio = Double.NaN;
        if (last.volume() > 0) {
            double s = 0; int c = 0;
            for (int i = Math.max(0, n - 21); i < n - 1; i++) { s += done.get(i).volume(); c++; }
            volRatio = c == 0 || s <= 0 ? 0 : last.volume() / (s / c);
            if (volRatio < p.minVolumeRatio())
                return OrbSetup.Signal.idle(f("Broke %.2f on weak volume (%.1fx average, need %.1fx)", level, volRatio, p.minVolumeRatio()), spot, level, vwap, atr);
        }

        double entry = last.close();
        double stop = low - 0.1 * atr;
        double risk = entry - stop;
        if (risk > p.maxStopAtr() * atr)
            return OrbSetup.Signal.idle(f("Broke %.2f, but the stop would be %.1fx the 1-minute range away (too wide for a scalp)", level, risk / atr), spot, level, vwap, atr);
        if (risk < p.minStopAtr() * atr) { risk = p.minStopAtr() * atr; stop = entry - risk; }
        double target = entry + p.targetR() * risk;
        double strength = (entry - level) / atr + (Double.isNaN(volRatio) ? 0 : 0.25 * Math.min(volRatio, 4));
        Instant validUntil = last.time().plusSeconds(60L + p.validSeconds());
        String status = f("Scalp: broke the %d-minute high %.2f above VWAP %.2f", p.breakoutBars(), level, vwap)
                + (Double.isNaN(volRatio) ? "" : f(", volume %.1fx", volRatio));
        return new OrbSetup.Signal(true, OrbSetup.Dir.CE, status, spot, level, vwap, atr, entry, stop, target, risk,
                last.time(), validUntil, strength);
    }
}
