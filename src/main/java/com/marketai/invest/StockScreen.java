package com.marketai.invest;

import com.marketai.audit.Ohlcv;

import java.util.List;
import java.util.Optional;

/**
 * Price-and-volume screen for long-only investment ideas, from daily candles (oldest first). Pure: no network, no AI.
 * Two lists: "quality" (liquid stocks in a healthy uptrend, weeks to months) and "penny" (price up to a limit, liquid enough to trade,
 * trend just turned up, not already spiked). It also works out a stop, a nearby target and a second target from the chart.
 * The screen only shortlists. A shortlisted stock still has to pass the AI's check of fundamentals and news before anything is sent.
 */
public final class StockScreen {
    public static final double MIN_VALUE_QUALITY = 5e7;   // INR 5 crore traded a day (20-day average)
    public static final double MIN_VALUE_PENNY = 2.5e6;   // INR 25 lakh a day: below this you cannot get out
    public static final double PENNY_FLOOR = 5.0;          // below INR 5 is not screened
    public static final int MIN_BARS = 126;
    public static final double MIN_SCORE = 60;
    public static final double MIN_REWARD_RISK = 1.5;

    public record Metrics(String symbol, double close, double sma50, double sma200, double high52, double low52,
                          double ret1m, double ret3m, double ret6m, double ret12m, double avgValue20, double volRatio,
                          double atr14, double swingLow20, double resistance, double maxDayGain20, int bars) {}

    public record Levels(double stop, double target1, double target2, double rewardRisk) {}

    public record Pick(Metrics metrics, String kind, double score, Levels levels) {}

    private StockScreen() { }

    public static Optional<Metrics> metrics(String symbol, List<Ohlcv> d) {
        int n = d == null ? 0 : d.size();
        if (n < MIN_BARS) return Optional.empty();
        double close = d.get(n - 1).close();
        if (!(close > 0)) return Optional.empty();
        int look = Math.min(n, 250);
        double hi = 0, lo = Double.MAX_VALUE;
        for (int i = n - look; i < n; i++) { hi = Math.max(hi, d.get(i).high()); lo = Math.min(lo, d.get(i).low()); }
        double sma50 = smaClose(d, 50), sma200 = n >= 200 ? smaClose(d, 200) : smaClose(d, n);
        double r1 = ret(d, 21), r3 = ret(d, 63), r6 = ret(d, 126), r12 = n > 250 ? ret(d, 250) : ret(d, n - 1);
        double value = 0; int cnt = Math.min(20, n);
        for (int i = n - cnt; i < n; i++) value += d.get(i).close() * d.get(i).volume();
        value /= cnt;
        double v5 = avgVol(d, 5), v50 = avgVol(d, Math.min(50, n));
        double volRatio = v50 > 0 ? v5 / v50 : 0;
        double atr = 0; int an = Math.min(14, n - 1);
        for (int i = n - an; i < n; i++) {
            var b = d.get(i); double pc = d.get(i - 1).close();
            atr += Math.max(b.high() - b.low(), Math.max(Math.abs(b.high() - pc), Math.abs(b.low() - pc)));
        }
        atr /= an;
        double swingLow = Double.MAX_VALUE;
        for (int i = n - 20; i < n; i++) swingLow = Math.min(swingLow, d.get(i).low());
        double maxGain = 0;
        for (int i = n - 20; i < n; i++) maxGain = Math.max(maxGain, d.get(i).close() / d.get(i - 1).close() - 1);
        return Optional.of(new Metrics(symbol, close, sma50, sma200, hi, lo, r1, r3, r6, r12, value, volRatio, atr, swingLow,
                resistance(d, close), maxGain, n));
    }

    /** Nearest swing high above the price in the last 120 bars (a bar higher than the 3 bars either side); NaN when none. */
    static double resistance(List<Ohlcv> d, double close) {
        int n = d.size(), from = Math.max(3, n - 120);
        double best = Double.NaN;
        for (int i = from; i < n - 3; i++) {
            double h = d.get(i).high();
            if (h <= close * 1.02) continue;
            boolean peak = true;
            for (int k = 1; k <= 3 && peak; k++) peak = h >= d.get(i - k).high() && h >= d.get(i + k).high();
            if (peak && (Double.isNaN(best) || h < best)) best = h;
        }
        return best;
    }

    private static double smaClose(List<Ohlcv> d, int len) {
        int n = d.size(); double s = 0;
        for (int i = n - len; i < n; i++) s += d.get(i).close();
        return s / len;
    }

    private static double avgVol(List<Ohlcv> d, int len) {
        int n = d.size(); double s = 0;
        for (int i = n - len; i < n; i++) s += d.get(i).volume();
        return s / len;
    }

    private static double ret(List<Ohlcv> d, int bars) {
        int n = d.size();
        if (bars <= 0 || n - 1 - bars < 0) return 0;
        double base = d.get(n - 1 - bars).close();
        return base > 0 ? d.get(n - 1).close() / base - 1 : 0;
    }

    /** 0 to 100: how healthy the uptrend of a liquid stock looks. */
    public static double qualityScore(Metrics m) {
        if (m.avgValue20() < MIN_VALUE_QUALITY || m.bars() < 200) return 0;
        double s = 0;
        if (m.close() > m.sma50()) s += 15;
        if (m.sma50() > m.sma200()) s += 15;
        if (m.close() > m.sma200()) s += 10;
        if (m.ret3m() >= 0.05 && m.ret3m() <= 0.60) s += 15; else if (m.ret3m() > 0) s += 5;
        if (m.ret6m() > 0.10) s += 10;
        if (m.ret12m() > 0.15) s += 5;
        double off = m.high52() > 0 ? 1 - m.close() / m.high52() : 1;
        if (off <= 0.10) s += 15; else if (off <= 0.20) s += 8;
        if (m.volRatio() >= 1.2) s += 10;
        if (m.ret1m() > 0.35) s -= 20;
        if (m.close() > m.sma50() * 1.25) s -= 15;
        return Math.max(0, Math.min(100, s));
    }

    /** 0 to 100 for a penny stock whose trend just turned up on rising volume. 0 when it fails a hard filter. */
    public static double pennyScore(Metrics m, double pennyMax) {
        if (m.close() > pennyMax || m.close() < PENNY_FLOOR) return 0;
        if (m.avgValue20() < MIN_VALUE_PENNY || m.bars() < 200) return 0;
        if (m.close() <= m.sma200()) return 0;           // not in a downtrend
        if (m.ret6m() < 0.10 || m.ret6m() > 1.50) return 0; // turning up, but not already a rocket
        if (m.ret1m() > 0.40) return 0;                    // just spiked
        if (m.maxDayGain20() > 0.15) return 0;             // a +15% day in the last month looks like a pump
        double s = 25;
        if (m.sma50() > m.sma200()) s += 15;
        if (m.close() > m.sma50()) s += 10;
        double off = m.high52() > 0 ? 1 - m.close() / m.high52() : 1;
        if (off <= 0.15) s += 20; else if (off <= 0.30) s += 10;
        if (m.volRatio() >= 1.3) s += 15; else if (m.volRatio() >= 1.0) s += 5;
        if (m.ret3m() > 0.05) s += 10;
        if (m.avgValue20() >= 1e7) s += 5;
        return Math.min(100, s);
    }

    /** Stop below the recent low (at most max-risk away), nearest swing high as target 1, a measured move as target 2. */
    public static Levels levels(Metrics m, double maxRisk) {
        double c = m.close(), atr = m.atr14();
        double stop = Math.max(c - 2.5 * atr, m.swingLow20() - 0.5 * atr);
        stop = Math.min(stop, c * 0.97);
        stop = Math.max(stop, c * (1 - maxRisk));
        double t1 = !Double.isNaN(m.resistance()) && m.resistance() >= c * 1.04 ? m.resistance() : c + 3 * atr;
        t1 = Math.max(t1, c * 1.04);
        t1 = Math.min(t1, c * 1.30);
        double t2 = t1 + (t1 - c);
        if (m.high52() > t2) t2 = m.high52();
        double risk = c - stop;
        double rr = risk > 0 ? (t1 - c) / risk : 0;
        return new Levels(round(stop), round(t1), round(t2), Math.round(rr * 100) / 100.0);
    }

    public static Optional<Pick> quality(Metrics m) {
        double s = qualityScore(m);
        if (s < MIN_SCORE) return Optional.empty();
        var lv = levels(m, 0.12);
        return lv.rewardRisk() >= MIN_REWARD_RISK ? Optional.of(new Pick(m, "QUALITY", s, lv)) : Optional.empty();
    }

    public static Optional<Pick> penny(Metrics m, double pennyMax) {
        double s = pennyScore(m, pennyMax);
        if (s < MIN_SCORE) return Optional.empty();
        var lv = levels(m, 0.25);
        return lv.rewardRisk() >= MIN_REWARD_RISK ? Optional.of(new Pick(m, "PENNY", s, lv)) : Optional.empty();
    }

    static double round(double v) { return Math.round(v * 100) / 100.0; }
}
