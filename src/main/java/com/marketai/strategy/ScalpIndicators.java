package com.marketai.strategy;

import com.marketai.audit.Candles;
import com.marketai.audit.Ohlcv;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Everything the AI scalper looks at for one index, computed from 1-minute candles: the last 30 candles, the 1-minute
 * EMA9 and EMA21 (the "double EMA" pair), a DEMA9, VWAP with its slope, the 5-minute trend, the normal 1- and 5-minute
 * ranges, swing levels, the opening range, yesterday's levels and the shape of the last candle.
 *
 * It also lists "events": things worth a look for a long call (VWAP reclaimed, EMA9 crossing above EMA21, a bounce off
 * EMA21 or VWAP in an uptrend, a break of the recent high, a strong green candle, the opening range or yesterday's high
 * broken). They only wake the AI up; they never decide a trade. No event = no AI call = no cost.
 * Pure: no I/O, no clock; everything comes from the arguments.
 */
public final class ScalpIndicators {
    private ScalpIndicators() {}

    /** VWAP starts at 09:45. */
    public static final int VWAP_FROM_MIN = 9 * 60 + 45;

    /** data = what the AI sees; spot = the price used for stop and target checks; events = why the AI was woken. */
    public record Snap(Map<String, Object> data, double spot, double range1, double range5, List<String> events) {}

    static double r2(double v) { return Math.round(v * 100) / 100.0; }

    private static String f(String fmt, Object... a) { return String.format(Locale.ROOT, fmt, a); }

    /** EMA at every point; the first value seeds the average. */
    static List<Double> emaSeries(List<Double> v, int n) {
        var out = new ArrayList<Double>(v.size());
        double a = 2.0 / (n + 1), e = 0;
        for (int i = 0; i < v.size(); i++) {
            e = i == 0 ? v.get(0) : a * v.get(i) + (1 - a) * e;
            out.add(e);
        }
        return out;
    }

    /** Double EMA (DEMA): 2 x EMA minus the EMA of that EMA. It follows price with less lag than a plain EMA. */
    static double dema(List<Double> closes, int n) {
        var e = emaSeries(closes, n);
        var ee = emaSeries(e, n);
        return 2 * e.get(e.size() - 1) - ee.get(ee.size() - 1);
    }

    private static double last(List<Double> v) { return v.get(v.size() - 1); }

    /**
     * @param minutes 1-minute candles, ascending: today plus the end of the previous session (for the EMAs)
     * @param daily   daily candles, ascending (yesterday's high, low and close)
     * @param liveSpot the live price, or NaN to use the last completed candle's close
     * @return null when there is not enough data yet
     */
    public static Snap build(String symbol, List<Ohlcv> minutes, List<Ohlcv> daily, Instant now, double liveSpot) {
        LocalDate today = Candles.day(now);
        var done = new ArrayList<Ohlcv>(minutes.size());
        for (Ohlcv b : minutes) if (!b.time().plusSeconds(60).isAfter(now)) done.add(b);
        var tb = Candles.forDay(done, today);
        int n = done.size(), t = tb.size();
        if (t < 12 || n < 45) return null;
        Ohlcv lastBar = done.get(n - 1), prevBar = done.get(n - 2);
        if (!Candles.day(lastBar.time()).equals(today)) return null;
        double range1 = Candles.averageRange(done.subList(Math.max(0, n - 15), n - 1), 14);
        var five = Candles.aggregate(done, 5, now);
        if (!(range1 > 0) || five.size() < 22) return null;
        double range5 = Candles.averageRange(five.subList(five.size() - 21, five.size() - 1), 20);

        double close = lastBar.close(), prevClose = prevBar.close();
        double spot = liveSpot > 0 ? liveSpot : close;

        var closes1 = Candles.closes(done.subList(Math.max(0, n - 150), n));
        var e9s = emaSeries(closes1, 9);
        var e21s = emaSeries(closes1, 21);
        int sz = e9s.size();
        double e9 = last(e9s), e21 = last(e21s), e9p = e9s.get(sz - 2), e21p = e21s.get(sz - 2), e9ago = e9s.get(sz - 6);
        double dema9 = dema(closes1, 9);
        // how long the EMA9/EMA21 relationship has been as it is now
        boolean above = e9 > e21;
        int bars = 0;
        for (int i = sz - 1; i >= 0 && (e9s.get(i) > e21s.get(i)) == above; i--) bars++;

        // VWAP is anchored at 09:45 (the first half hour is too noisy); before that, or with fewer than 5 candles, there is no VWAP
        var tv = new ArrayList<Ohlcv>();
        for (Ohlcv b : tb) if (Candles.minuteOfDay(b.time()) >= VWAP_FROM_MIN) tv.add(b);
        double vwap = tv.size() >= 5 ? ScalpSetup.sessionVwap(tv) : Double.NaN;
        double vwapAgo = tv.size() >= 15 ? ScalpSetup.sessionVwap(tv.subList(0, tv.size() - 10)) : Double.NaN;
        boolean hasVwap = !Double.isNaN(vwap);

        var closes5 = Candles.closes(five.subList(Math.max(0, five.size() - 60), five.size()));
        double e9m5 = Candles.ema(closes5, 9), e20m5 = Candles.ema(closes5, 20);
        String trend5 = e9m5 > e20m5 && spot > e20m5 ? "UP" : e9m5 < e20m5 && spot < e20m5 ? "DOWN" : "MIXED";

        double dayHigh = -1e18, dayLow = 1e18;
        for (Ohlcv b : tb) { dayHigh = Math.max(dayHigh, b.high()); dayLow = Math.min(dayLow, b.low()); }

        int lastMin = Candles.minuteOfDay(lastBar.time());
        double orHigh = Double.NaN, orLow = Double.NaN;
        if (lastMin >= Candles.OPEN_MIN + 15) {
            orHigh = -1e18; orLow = 1e18;
            for (Ohlcv b : tb) {
                int m = Candles.minuteOfDay(b.time());
                if (m >= Candles.OPEN_MIN && m < Candles.OPEN_MIN + 15) { orHigh = Math.max(orHigh, b.high()); orLow = Math.min(orLow, b.low()); }
            }
        }

        double recentHigh = -1e18, recentLow = 1e18;
        for (Ohlcv b : tb.subList(Math.max(0, t - 21), t - 1)) { recentHigh = Math.max(recentHigh, b.high()); recentLow = Math.min(recentLow, b.low()); }
        double high10 = -1e18;
        for (Ohlcv b : tb.subList(Math.max(0, t - 11), t - 1)) high10 = Math.max(high10, b.high());

        var before = Candles.before(daily, today);
        Ohlcv pd = before.isEmpty() ? null : before.get(before.size() - 1);

        double range = lastBar.high() - lastBar.low();
        double closePos = range > 0 ? (close - lastBar.low()) / range : 0.5;
        double body = range > 0 ? Math.abs(close - lastBar.open()) / range : 0;
        boolean green = close > lastBar.open();

        // exhaustion, failed breakout and regime: so the AI does not chase or buy into chop
        int greenStreak = 0;
        for (int i = t - 1; i >= 0 && tb.get(i).close() > tb.get(i).open(); i--) greenStreak++;
        int redStreak = 0;
        for (int i = t - 1; i >= 0 && tb.get(i).close() < tb.get(i).open(); i--) redStreak++;
        double run10 = (close - tb.get(t - 11).close()) / range1;
        boolean failedUp = false, failedDown = false;
        if (t >= 30) {
            double lvl = -1e18;
            for (Ohlcv b : tb.subList(t - 26, t - 6)) lvl = Math.max(lvl, b.high());
            boolean poked = false;
            for (Ohlcv b : tb.subList(t - 6, t)) if (b.high() > lvl) poked = true;
            failedUp = poked && close < lvl;
            double lo = 1e18;
            for (Ohlcv b : tb.subList(t - 26, t - 6)) lo = Math.min(lo, b.low());
            boolean dipped = false;
            for (Ohlcv b : tb.subList(t - 6, t)) if (b.low() < lo) dipped = true;
            failedDown = dipped && close > lo;
        }
        int crosses = 0;
        if (t >= 20) {
            int base = closes1.size() - 20;
            for (int i = base + 1; i < closes1.size(); i++)
                if ((closes1.get(i) > e21s.get(i)) != (closes1.get(i - 1) > e21s.get(i - 1))) crosses++;
        }
        double range20 = (recentHigh - recentLow) / range1;
        var reg = MarketRegime.classify(done, e21, e21s.get(Math.max(0, sz - 11)), range1, crosses, range20, above, trend5);
        String regime = reg.name();

        var d = new LinkedHashMap<String, Object>();
        d.put("symbol", symbol);
        d.put("lastCandleEnds", f("%02d:%02d", (lastMin + 1) / 60, (lastMin + 1) % 60));
        d.put("price", r2(spot));
        d.put("range1m", r2(range1));
        d.put("range5m", r2(range5));
        d.put("trueAtr1m", r2(Candles.atr(done.subList(Math.max(0, n - 16), n - 1), 14)));
        var c30 = new ArrayList<List<Double>>();
        for (Ohlcv b : tb.subList(Math.max(0, t - 30), t)) c30.add(List.of(r2(b.open()), r2(b.high()), r2(b.low()), r2(b.close())));
        d.put("last30x1mOHLC", c30);
        d.put("ema9_1m", r2(e9));
        d.put("ema21_1m", r2(e21));
        d.put("dema9_1m", r2(dema9));
        d.put("ema9AboveEma21", above);
        d.put("barsSinceEmaSideChanged", bars);
        d.put("emaGapInRanges", r2((e9 - e21) / range1));
        d.put("ema9SlopeRanges5bars", r2((e9 - e9ago) / range1));
        d.put("priceVsEma21InRanges", r2((spot - e21) / range1));
        d.put("priceVsDema9InRanges", r2((spot - dema9) / range1));
        if (hasVwap) {
            d.put("vwapAnchoredFrom", "09:45");
            d.put("vwapKind", "average price of the session, not volume-weighted (an index has no traded volume)");
            d.put("vwap", r2(vwap));
            if (!Double.isNaN(vwapAgo)) d.put("vwapSlopeRanges10bars", r2((vwap - vwapAgo) / range1));
            d.put("priceVsVwapInRanges", r2((spot - vwap) / range1));
        } else d.put("vwap", "not available before 09:50 (it starts at 09:45); use the EMAs and price action");
        d.put("trend5m", trend5);
        d.put("ema9_5m", r2(e9m5));
        d.put("ema20_5m", r2(e20m5));
        d.put("dayOpen", r2(tb.get(0).open()));
        d.put("dayHigh", r2(dayHigh));
        d.put("dayLow", r2(dayLow));
        if (pd != null) { d.put("prevHigh", r2(pd.high())); d.put("prevLow", r2(pd.low())); d.put("prevClose", r2(pd.close())); }
        if (!Double.isNaN(orHigh)) { d.put("openingRangeHigh", r2(orHigh)); d.put("openingRangeLow", r2(orLow)); }
        d.put("recentHigh20m", r2(recentHigh));
        d.put("recentLow20m", r2(recentLow));
        d.put("distToRecentHighInRanges", r2((recentHigh - spot) / range1));
        d.put("distToRecentLowInRanges", r2((spot - recentLow) / range1));
        var lc = new LinkedHashMap<String, Object>();
        lc.put("green", green);
        lc.put("rangeInRanges", r2(range / range1));
        lc.put("closePositionInRange", r2(closePos));
        lc.put("bodyShare", r2(body));
        d.put("lastCandle", lc);
        d.put("regime", regime);
        d.put("regimeFacts", reg.view());
        d.put("emaCrossesLast20m", crosses);
        d.put("range20mInRanges", r2(range20));
        d.put("greenCandlesInARow", greenStreak);
        d.put("runLast10mInRanges", r2(run10));
        d.put("failedBreakoutAbove", failedUp);
        d.put("redCandlesInARow", redStreak);
        d.put("failedBreakdownBelow", failedDown);

        // events: reasons to look, for a long call (and below, for a long put)
        var ev = new ArrayList<String>();
        if (hasVwap && prevClose <= vwap && close > vwap) ev.add("price reclaimed VWAP");
        if (e9p <= e21p && e9 > e21) ev.add("EMA9 crossed above EMA21");
        double lowRecent = 1e18;
        for (Ohlcv b : tb.subList(Math.max(0, t - 5), t)) lowRecent = Math.min(lowRecent, b.low());
        if (above && green && close > e9 && lowRecent <= e21 + 0.1 * range1) ev.add("bounce off EMA21 in an uptrend");
        if (hasVwap && above && green && close > vwap && lowRecent <= vwap + 0.1 * range1 && lowRecent < close - 0.5 * range1) ev.add("bounce off VWAP in an uptrend");
        if (close > high10 && prevClose <= high10) ev.add("broke the 10-minute high");
        if (green && range >= 1.5 * range1 && closePos >= 0.7) ev.add("strong green candle");
        if (!Double.isNaN(orHigh) && close > orHigh && prevClose <= orHigh) ev.add("broke the opening range high");
        if (pd != null && close > pd.high() && prevClose <= pd.high()) ev.add("broke yesterday's high");
        // the mirror image, for a long put
        double low10 = 1e18;
        for (Ohlcv b : tb.subList(Math.max(0, t - 11), t - 1)) low10 = Math.min(low10, b.low());
        double highRecent = -1e18;
        for (Ohlcv b : tb.subList(Math.max(0, t - 5), t)) highRecent = Math.max(highRecent, b.high());
        boolean red = close < lastBar.open();
        if (hasVwap && prevClose >= vwap && close < vwap) ev.add("price lost VWAP");
        if (e9p >= e21p && e9 < e21) ev.add("EMA9 crossed below EMA21");
        if (!above && red && close < e9 && highRecent >= e21 - 0.1 * range1) ev.add("rejected at EMA21 in a downtrend");
        if (hasVwap && !above && red && close < vwap && highRecent >= vwap - 0.1 * range1 && highRecent > close + 0.5 * range1) ev.add("rejected at VWAP in a downtrend");
        if (close < low10 && prevClose >= low10) ev.add("broke the 10-minute low");
        if (red && range >= 1.5 * range1 && closePos <= 0.3) ev.add("strong red candle");
        if (!Double.isNaN(orLow) && close < orLow && prevClose >= orLow) ev.add("broke the opening range low");
        if (pd != null && close < pd.low() && prevClose >= pd.low()) ev.add("broke yesterday's low");
        // a poke through the 20-minute low (or high) that failed, then price taking the other side back: worth a look the other way
        if (failedDown && green && close > e9) ev.add("reclaimed the 20-minute low after a failed breakdown");
        if (failedUp && red && close < e9) ev.add("rejected back below the 20-minute high after a failed breakout");
        d.put("events", ev);
        // only the local Java scalper reads these; they are left out of what an AI model is sent (ScalpAi.decide)
        d.put("localFacts", com.marketai.ai.LocalFacts.of(tb, e9s, e21s, range1, new double[]{high10, recentHigh, orHigh, pd == null ? Double.NaN : pd.high()}, new double[]{low10, recentLow, orLow, pd == null ? Double.NaN : pd.low()}));
        return new Snap(d, spot, range1, range5, List.copyOf(ev));
    }
}
