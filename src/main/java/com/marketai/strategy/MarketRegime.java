package com.marketai.strategy;

import com.marketai.audit.Ohlcv;

import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;

/**
 * Names the kind of market the AI scalper is looking at. It guides which setups make sense; it never places a trade.
 * TREND_UP / TREND_DOWN, SIDEWAYS, BREAKOUT_TRANSITION (a quiet range is starting to expand), HIGH_VOLATILITY, LOW_VOLATILITY, MIXED.
 * Pure.
 */
public final class MarketRegime {
    private MarketRegime() {}

    /** @param efficiency 0..1, how straight the last 20 minutes were (1 = one way, 0 = went nowhere)
     *  @param slope EMA21 change over 10 candles, in normal 1-minute ranges
     *  @param volPercentile how tall the last 10 candles are against the rest of the data (0..100)
     *  @param expansion the last 5 candles' average height against the 20 before them */
    public record Result(String name, double efficiency, double slope, double volPercentile, double expansion) {
        public Map<String, Object> view() {
            var m = new LinkedHashMap<String, Object>();
            m.put("efficiency20m", r2(efficiency)); m.put("ema21SlopeRanges10bars", r2(slope));
            m.put("volatilityPercentile", Math.round(volPercentile)); m.put("rangeExpansion", r2(expansion));
            return m;
        }
    }

    private static double r2(double v) { return Math.round(v * 100) / 100.0; }

    private static double avgRange(List<Ohlcv> b, int from, int to) {
        double s = 0; int n = 0;
        for (int i = Math.max(0, from); i < to; i++) { s += b.get(i).high() - b.get(i).low(); n++; }
        return n == 0 ? 0 : s / n;
    }

    /** @param bars completed 1-minute candles, oldest first (today plus the end of the day before); at least 30
     *  @param crosses times price crossed the EMA21 in 20 minutes; range20 the 20-minute range in normal 1-minute ranges */
    public static Result classify(List<Ohlcv> bars, double ema21Now, double ema21TenAgo, double range1, int crosses, double range20, boolean ema9Above, String trend5) {
        int n = bars.size();
        double path = 0;
        for (int i = Math.max(1, n - 20); i < n; i++) path += Math.abs(bars.get(i).close() - bars.get(i - 1).close());
        double eff = path > 0 ? Math.abs(bars.get(n - 1).close() - bars.get(Math.max(0, n - 21)).close()) / path : 0;
        double slope = range1 > 0 ? (ema21Now - ema21TenAgo) / range1 : 0;
        double now10 = avgRange(bars, n - 10, n);
        int below = 0, total = 0;
        for (int e = n - 10; e >= 10; e -= 5) { total++; if (avgRange(bars, e - 10, e) < now10) below++; }
        double pct = total < 5 ? 50 : 100.0 * below / total;
        double prior = avgRange(bars, n - 25, n - 5), exp = prior > 0 ? avgRange(bars, n - 5, n) / prior : 1;
        String name;
        if (pct >= 95 && exp >= 2.0) name = "HIGH_VOLATILITY";
        else if (crosses >= 4 && range20 <= 7) name = exp >= 1.6 && eff >= 0.3 ? "BREAKOUT_TRANSITION" : "SIDEWAYS";
        else if (pct <= 5 && range20 <= 3) name = "LOW_VOLATILITY";
        else if (ema9Above && "UP".equals(trend5)) name = "TREND_UP";
        else if (!ema9Above && "DOWN".equals(trend5)) name = "TREND_DOWN";
        else name = exp >= 1.6 && eff >= 0.4 ? "BREAKOUT_TRANSITION" : "MIXED";
        return new Result(name, eff, slope, pct, exp);
    }
}
