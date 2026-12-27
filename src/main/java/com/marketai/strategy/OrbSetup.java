package com.marketai.strategy;

import com.marketai.audit.Candles;
import com.marketai.audit.Ohlcv;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;

/**
 * Opening-range breakout on the UNDERLYING (index or stock), shared by live signals and the backtester.
 *
 * Opening range = high/low of the first orMinutes one-minute candles from 09:15 IST.
 * Signal (CE) = the last COMPLETED 5-minute candle after the range closes above (range high + buffer)
 *              while the 5-minute candle before it did not, and the 5-minute EMA9 is not below EMA20.
 * PE is the mirror image. Filters: range width must be between minOrRatio and maxOrRatio of the
 * average daily range of the last 14 sessions; no new signal from latestEntryMinute.
 * Stop = the breakout candle's opposite extreme, at least minStopAtr and at most maxStopAtr times the
 * average 5-minute range (wider than that: no trade). Target = entry reference + targetR x risk.
 */
public final class OrbSetup {
    private OrbSetup() {}

    public enum Dir { CE, PE }

    public record Params(int orMinutes, int latestEntryMinute, double bufferAtr, double minOrRatio, double maxOrRatio,
                         double minStopAtr, double maxStopAtr, double targetR, boolean trendFilter) {
        public static Params defaults() { return new Params(15, 14 * 60 + 30, 0.10, 0.15, 0.90, 0.50, 2.0, 2.0, true); }
    }

    /** active=true only for a fresh breakout. Prices are underlying prices. */
    public record Signal(boolean active, Dir dir, String status, double spot, double orHigh, double orLow, double atr5,
                         double entryRef, double stop, double target, double riskPts, Instant breakoutStart,
                         Instant validUntil, double strengthAtr) {
        static Signal idle(String status, double spot, double orHigh, double orLow, double atr5) {
            return new Signal(false, null, status, spot, orHigh, orLow, atr5, 0, 0, 0, 0, null, null, 0);
        }
    }

    private static String f(String fmt, Object... a) { return String.format(Locale.ROOT, fmt, a); }

    /**
     * @param minutes    1-minute candles of the underlying, ascending, completed only; must include today
     *                   and at least the previous session (for the 5-minute range and trend).
     * @param dailyBefore completed daily candles before today, ascending.
     * @param now        evaluation time.
     */
    public static Signal evaluate(List<Ohlcv> minutes, List<Ohlcv> dailyBefore, Instant now, Params p) {
        int nowMin = Candles.minuteOfDay(now);
        int orEnd = Candles.OPEN_MIN + p.orMinutes();
        LocalDate today = Candles.day(now);
        var todayBars = Candles.forDay(minutes, today);
        double spot = todayBars.isEmpty() ? Double.NaN : todayBars.get(todayBars.size() - 1).close();
        if (!Candles.isSession(now)) return Signal.idle("Market closed", spot, 0, 0, 0);
        if (nowMin < orEnd) return Signal.idle("Building the opening range until " + hhmm(orEnd), spot, 0, 0, 0);

        double orH = -Double.MAX_VALUE, orL = Double.MAX_VALUE;
        int orCount = 0;
        for (Ohlcv b : todayBars) {
            int m = Candles.minuteOfDay(b.time());
            if (m >= Candles.OPEN_MIN && m < orEnd) { orH = Math.max(orH, b.high()); orL = Math.min(orL, b.low()); orCount++; }
        }
        if (orCount < Math.max(1, p.orMinutes() - 2)) return Signal.idle("Opening range incomplete (" + orCount + "/" + p.orMinutes() + " candles)", spot, 0, 0, 0);

        var m5 = Candles.aggregate(minutes, 5, now);
        if (m5.size() < 15) return Signal.idle("Not enough 5-minute history", spot, orH, orL, 0);
        double atr = Candles.averageRange(m5, 14);
        if (!(atr > 0)) return Signal.idle("5-minute range is zero", spot, orH, orL, 0);

        if (dailyBefore == null || dailyBefore.size() < 5) return Signal.idle("Not enough daily history", spot, orH, orL, atr);
        double dr = Candles.averageRange(dailyBefore, 14);
        double ratio = dr > 0 ? (orH - orL) / dr : 0;
        if (ratio < p.minOrRatio()) return Signal.idle(f("Opening range too narrow (%.0f%% of a normal day)", ratio * 100), spot, orH, orL, atr);
        if (ratio > p.maxOrRatio()) return Signal.idle(f("Opening range too wide (%.0f%% of a normal day)", ratio * 100), spot, orH, orL, atr);

        int lastIdx = -1;
        for (int i = m5.size() - 1; i >= 0; i--) {
            Ohlcv b = m5.get(i);
            if (Candles.day(b.time()).equals(today) && Candles.minuteOfDay(b.time()) >= orEnd) { lastIdx = i; break; }
            if (!Candles.day(b.time()).equals(today)) break;
        }
        if (lastIdx < 1) return Signal.idle("Waiting for the first 5-minute candle after " + hhmm(orEnd), spot, orH, orL, atr);
        Ohlcv last = m5.get(lastIdx);
        double prevClose = m5.get(lastIdx - 1).close();
        double buffer = p.bufferAtr() * atr, up = orH + buffer, dn = orL - buffer;
        boolean breakUp = last.close() > up && prevClose <= up;
        boolean breakDn = last.close() < dn && prevClose >= dn;
        if (!breakUp && !breakDn) {
            String where = last.close() > up ? "Above the range high (breakout happened earlier)"
                    : last.close() < dn ? "Below the range low (breakdown happened earlier)" : "Inside the opening range";
            return Signal.idle(where, spot, orH, orL, atr);
        }
        if (Candles.minuteOfDay(last.time()) + 5 > p.latestEntryMinute())
            return Signal.idle("Breakout after " + hhmm(p.latestEntryMinute()) + ": no new entries", spot, orH, orL, atr);

        Dir dir = breakUp ? Dir.CE : Dir.PE;
        if (p.trendFilter()) {
            var closes = Candles.closes(m5.subList(Math.max(0, lastIdx - 59), lastIdx + 1));
            double e9 = Candles.ema(closes, 9), e20 = Candles.ema(closes, 20);
            if (dir == Dir.CE && e9 < e20) return Signal.idle("Breakout above the range, but the 5-minute trend is down", spot, orH, orL, atr);
            if (dir == Dir.PE && e9 > e20) return Signal.idle("Breakdown below the range, but the 5-minute trend is up", spot, orH, orL, atr);
        }
        double entry = last.close();
        double stop = dir == Dir.CE ? last.low() : last.high();
        double risk = Math.abs(entry - stop);
        if (risk > p.maxStopAtr() * atr)
            return Signal.idle(f("Breakout candle too large: stop would be %.1fx the normal 5-minute range", risk / atr), spot, orH, orL, atr);
        if (risk < p.minStopAtr() * atr) { risk = p.minStopAtr() * atr; stop = dir == Dir.CE ? entry - risk : entry + risk; }
        double target = dir == Dir.CE ? entry + p.targetR() * risk : entry - p.targetR() * risk;
        double strength = (dir == Dir.CE ? entry - orH : orL - entry) / atr;
        Instant validUntil = last.time().plusSeconds(600); // the next 5-minute candle
        String status = (dir == Dir.CE ? "Breakout above " : "Breakdown below ") + f("%.2f", dir == Dir.CE ? orH : orL);
        return new Signal(true, dir, status, spot, orH, orL, atr, entry, stop, target, risk, last.time(), validUntil, strength);
    }

    public static String hhmm(int minuteOfDay) { return f("%02d:%02d", minuteOfDay / 60, minuteOfDay % 60); }
}
