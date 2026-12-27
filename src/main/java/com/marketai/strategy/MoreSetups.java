package com.marketai.strategy;

import com.marketai.audit.Candles;
import com.marketai.audit.Ohlcv;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Three more rule types for the strategy finder. Each works on the UNDERLYING's 1-minute candles (plus completed
 * daily candles before today), signals calls (CE) or puts (PE), and is used identically in history tests and live.
 *
 *  VWAP pullback       - in a 5-minute trend, price stretched away from VWAP, came back to it, and the current
 *                        1-minute candle turns back with the trend (closes beyond the previous candle's high/low).
 *  Previous-day break  - a completed 5-minute candle closes beyond yesterday's high (CE) or low (PE) for the first
 *                        time today, in line with the 5-minute trend.
 *  Bounce (calls only) - after a fall far below VWAP, a 1-minute candle closes back above VWAP for the first time
 *                        and above the previous three candles' highs, off a fresh low: a bounce on a down day.
 *  Range support       - (calls only) in a sideways 1-minute range that price has touched at least twice at the bottom,
 *                        a candle touches the support zone and turns up; the target stays inside the range.
 *  Gap reversal        - the day opened with a gap of at least minGapPct; after the opening range, a 5-minute candle
 *                        closes back through the range against the gap (gap up -> PE, gap down -> CE), aiming at
 *                        yesterday's close. Skipped when the gap left is too small to pay the target.
 */
public final class MoreSetups {
    private MoreSetups() {}

    public record VwapParams(double targetR, int startMinute, int latestEntryMinute, double stretchAtr, double minStopAtr, double maxStopAtr) {}
    public record BreakParams(double targetR, int startMinute, int latestEntryMinute, double bufferAtr, double minStopAtr, double maxStopAtr) {}
    public record BounceParams(double targetR, int startMinute, int latestEntryMinute, double dropAtr, double minStopAtr, double maxStopAtr) {}
    public record RangeParams(double targetR, int startMinute, int latestEntryMinute, int lookback, int minTouches, double minRangeAtr, double maxRangeAtr, double touchAtr) {}
    public record GapParams(double targetR, double minGapPct, int orMinutes, int latestEntryMinute, double maxStopAtr) {}

    private static String f(String fmt, Object... a) { return String.format(Locale.ROOT, fmt, a); }

    private static List<Ohlcv> completed(List<Ohlcv> minutes, Instant now) {
        var out = new ArrayList<Ohlcv>(minutes.size());
        for (Ohlcv b : minutes) if (!b.time().plusSeconds(60).isAfter(now)) out.add(b);
        return out;
    }

    private static OrbSetup.Signal idle(String s, double spot) { return OrbSetup.Signal.idle(s, spot, 0, 0, 0); }

    private static OrbSetup.Signal signal(OrbSetup.Dir dir, String status, double spot, double level, double ref, double atr,
                                          double entry, double stop, double targetR, Instant barTime, int barMinutes) {
        double risk = Math.abs(entry - stop);
        double target = dir == OrbSetup.Dir.CE ? entry + targetR * risk : entry - targetR * risk;
        return new OrbSetup.Signal(true, dir, status, spot, level, ref, atr, entry, stop, target, risk,
                barTime, barTime.plusSeconds(60L * barMinutes + 120), 1.0);
    }

    /** 5-minute trend: +1 up, -1 down, 0 unclear (EMA9 vs EMA20 of 5-minute closes). */
    private static int trend5(List<Ohlcv> five) {
        var c = Candles.closes(five.subList(Math.max(0, five.size() - 60), five.size()));
        if (c.size() < 20) return 0;
        double a = Candles.ema(c, 9), b = Candles.ema(c, 20);
        return a > b ? 1 : a < b ? -1 : 0;
    }

    // ------------------------------------------------------------------ VWAP pullback (1-minute)
    public static OrbSetup.Signal vwapPullback(List<Ohlcv> minutes, Instant now, VwapParams p) {
        LocalDate today = Candles.day(now);
        var done = completed(minutes, now);
        var t = Candles.forDay(done, today);
        double spot = t.isEmpty() ? Double.NaN : t.get(t.size() - 1).close();
        if (!Candles.isSession(now)) return idle("Market closed", spot);
        int nowMin = Candles.minuteOfDay(now);
        if (nowMin < p.startMinute()) return idle("VWAP pullbacks start at " + OrbSetup.hhmm(p.startMinute()), spot);
        if (t.size() < 30 || done.size() < 60) return idle("Waiting for 30 one-minute candles", spot);
        Ohlcv last = t.get(t.size() - 1), prev = t.get(t.size() - 2), prev2 = t.get(t.size() - 3);
        if (Candles.minuteOfDay(last.time()) + 1 > p.latestEntryMinute()) return idle("After " + OrbSetup.hhmm(p.latestEntryMinute()) + ": no new entries", spot);
        int n = done.size();
        double atr = Candles.averageRange(done.subList(Math.max(0, n - 15), n - 1), 14);
        if (!(atr > 0)) return idle("1-minute range is zero", spot);
        double vwap = ScalpSetup.sessionVwap(t);
        int tr = trend5(Candles.aggregate(done, 5, now));
        if (tr == 0) return idle("No clear 5-minute trend", spot);
        boolean up = tr > 0;
        var recent = t.subList(Math.max(0, t.size() - 30), t.size() - 1);
        var last5 = t.subList(t.size() - 6, t.size() - 1);
        double far = 0, touch = Double.MAX_VALUE, worst = Double.MAX_VALUE, extreme = up ? Double.MAX_VALUE : -Double.MAX_VALUE;
        for (Ohlcv b : recent) far = Math.max(far, up ? b.high() - vwap : vwap - b.low());
        for (Ohlcv b : last5) {
            touch = Math.min(touch, up ? b.low() - vwap : vwap - b.high());
            worst = Math.min(worst, touch);
            extreme = up ? Math.min(extreme, b.low()) : Math.max(extreme, b.high());
        }
        extreme = up ? Math.min(extreme, last.low()) : Math.max(extreme, last.high());
        if (far < p.stretchAtr() * atr) return idle(f("No stretch away from VWAP %.2f yet", vwap), spot);
        if (touch > 0.2 * atr) return idle(f("Waiting for a pullback to VWAP %.2f", vwap), spot);
        if (worst < -0.5 * atr) return idle(f("Pullback went through VWAP %.2f (trend in doubt)", vwap), spot);
        boolean turn = up ? last.close() > prev.high() && prev.close() <= prev2.high() : last.close() < prev.low() && prev.close() >= prev2.low();
        if (!turn) return idle(f("At VWAP %.2f, waiting for the turn", vwap), spot);
        double entry = last.close();
        double stop = up ? extreme - 0.1 * atr : extreme + 0.1 * atr;
        double risk = Math.abs(entry - stop);
        if (risk > p.maxStopAtr() * atr) return idle("Pullback too deep for a tight stop", spot);
        if (risk < p.minStopAtr() * atr) { risk = p.minStopAtr() * atr; stop = up ? entry - risk : entry + risk; }
        return signal(up ? OrbSetup.Dir.CE : OrbSetup.Dir.PE, f("VWAP pullback %s: bounced off VWAP %.2f", up ? "up" : "down", vwap),
                spot, vwap, vwap, atr, entry, stop, p.targetR(), last.time(), 1);
    }

    // ------------------------------------------------------------------ Bounce after a fall (1-minute, calls only)
    public static OrbSetup.Signal bounce(List<Ohlcv> minutes, Instant now, BounceParams p) {
        LocalDate today = Candles.day(now);
        var done = completed(minutes, now);
        var t = Candles.forDay(done, today);
        double spot = t.isEmpty() ? Double.NaN : t.get(t.size() - 1).close();
        if (!Candles.isSession(now)) return idle("Market closed", spot);
        if (Candles.minuteOfDay(now) < p.startMinute()) return idle("Bounces are watched from " + OrbSetup.hhmm(p.startMinute()), spot);
        if (t.size() < 30 || done.size() < 60) return idle("Waiting for 30 one-minute candles", spot);
        int s = t.size();
        Ohlcv last = t.get(s - 1), prev = t.get(s - 2);
        if (Candles.minuteOfDay(last.time()) + 1 > p.latestEntryMinute()) return idle("After " + OrbSetup.hhmm(p.latestEntryMinute()) + ": no new entries", spot);
        int n = done.size();
        double atr = Candles.averageRange(done.subList(Math.max(0, n - 15), n - 1), 14);
        if (!(atr > 0)) return idle("1-minute range is zero", spot);
        double vwap = ScalpSetup.sessionVwap(t);
        double dayLow = Double.MAX_VALUE; int lowIdx = -1;
        for (int i = 0; i < s; i++) if (t.get(i).low() < dayLow) { dayLow = t.get(i).low(); lowIdx = i; }
        if (vwap - dayLow < p.dropAtr() * atr) return idle(f("No deep fall below VWAP %.2f yet (need %.0fx the 1-minute range)", vwap, p.dropAtr()), spot);
        if (lowIdx < s - 21) return idle("The day's low is more than 20 minutes old: not a fresh bounce", spot);
        if (!(prev.close() <= vwap)) return idle(f("Waiting for a first close back above VWAP %.2f", vwap), spot);
        if (!(last.close() > vwap)) return idle(f("Still below VWAP %.2f", vwap), spot);
        double hh = -Double.MAX_VALUE;
        for (int i = s - 4; i < s - 1; i++) hh = Math.max(hh, t.get(i).high());
        if (!(last.close() > hh)) return idle(f("Back above VWAP %.2f, but not above the last three candles' highs", vwap), spot);
        if (last.close() - vwap > 2.0 * atr) return idle("Reclaim candle already too far above VWAP", spot);
        double low = Double.MAX_VALUE;
        for (int i = Math.max(0, s - 10); i < s; i++) low = Math.min(low, t.get(i).low());
        double entry = last.close(), stop = low - 0.1 * atr, risk = entry - stop;
        if (risk > p.maxStopAtr() * atr) return idle("The fall is too deep for a tight stop", spot);
        if (risk < p.minStopAtr() * atr) { risk = p.minStopAtr() * atr; stop = entry - risk; }
        return signal(OrbSetup.Dir.CE, f("Bounce: closed back above VWAP %.2f after a fall to %.2f", vwap, dayLow), spot, vwap, vwap, atr, entry, stop, p.targetR(), last.time(), 1);
    }

    // ------------------------------------------------------------------ Range scalp at support (1-minute, calls only)
    public static OrbSetup.Signal rangeSupport(List<Ohlcv> minutes, Instant now, RangeParams p) {
        LocalDate today = Candles.day(now);
        var done = completed(minutes, now);
        var t = Candles.forDay(done, today);
        double spot = t.isEmpty() ? Double.NaN : t.get(t.size() - 1).close();
        if (!Candles.isSession(now)) return idle("Market closed", spot);
        if (Candles.minuteOfDay(now) < p.startMinute()) return idle("Range scalps are watched from " + OrbSetup.hhmm(p.startMinute()), spot);
        int s = t.size();
        if (s < p.lookback() + 2 || done.size() < 60) return idle("Waiting for " + (p.lookback() + 2) + " one-minute candles", spot);
        Ohlcv last = t.get(s - 1);
        if (Candles.minuteOfDay(last.time()) + 1 > p.latestEntryMinute()) return idle("After " + OrbSetup.hhmm(p.latestEntryMinute()) + ": no new entries", spot);
        int n = done.size();
        double atr = Candles.averageRange(done.subList(Math.max(0, n - 15), n - 1), 14);
        if (!(atr > 0)) return idle("1-minute range is zero", spot);
        var window = t.subList(s - 1 - p.lookback(), s - 1);
        double hi = -Double.MAX_VALUE, lo = Double.MAX_VALUE;
        for (Ohlcv b : window) { hi = Math.max(hi, b.high()); lo = Math.min(lo, b.low()); }
        double width = hi - lo;
        if (width < p.minRangeAtr() * atr) return idle("The range is too narrow to trade", spot);
        if (width > p.maxRangeAtr() * atr) return idle("No contained range: price is moving too far", spot);
        int third = Math.max(1, window.size() / 3); // average of the first and last thirds, so one swing never looks like a trend
        double early = 0, late = 0;
        for (int i = 0; i < third; i++) { early += window.get(i).close(); late += window.get(window.size() - 1 - i).close(); }
        if (Math.abs(late - early) / third > 0.35 * width) return idle("Price is trending, not ranging", spot);
        double zone = lo + p.touchAtr() * atr;
        int touches = 0; boolean inZone = false;
        for (Ohlcv b : window) { boolean in = b.low() <= zone; if (in && !inZone) touches++; inZone = in; }
        if (touches < p.minTouches()) return idle(f("Support %.2f touched %d time(s), need %d", lo, touches, p.minTouches()), spot);
        if (!(last.low() <= zone)) return idle(f("Waiting for price to reach support %.2f", lo), spot);
        if (last.low() < lo - 0.5 * atr) return idle(f("Broke through support %.2f", lo), spot);
        if (!(last.close() > last.open() && last.close() > zone)) return idle(f("At support %.2f, waiting for a candle that turns up", lo), spot);
        double entry = last.close(), stop = Math.min(last.low(), lo) - 0.2 * atr, risk = entry - stop;
        if (risk > 3.0 * atr) return idle("The stop would be too wide for a range scalp", spot);
        if (risk < 0.8 * atr) { risk = 0.8 * atr; stop = entry - risk; }
        double target = entry + p.targetR() * risk;
        if (target > hi) return idle(f("Not enough room to the top of the range %.2f", hi), spot);
        return signal(OrbSetup.Dir.CE, f("Range scalp: turned up at support %.2f (range %.2f to %.2f)", lo, lo, hi), spot, lo, hi, atr, entry, stop, p.targetR(), last.time(), 1);
    }

    // ------------------------------------------------------------------ The same rules upside down, for puts
    /** Candles turned upside down (every price negated, high and low swapped): a rule written for rises then finds the same pattern in falls. */
    static List<Ohlcv> mirror(List<Ohlcv> bars) {
        var out = new ArrayList<Ohlcv>(bars.size());
        for (Ohlcv b : bars) out.add(new Ohlcv(b.time(), -b.open(), -b.low(), -b.high(), -b.close(), b.volume(), b.oi()));
        return out;
    }

    /** Turns a call signal found on mirrored candles into the put signal it stands for. */
    private static OrbSetup.Signal flip(OrbSetup.Signal s, String name) {
        if (!s.active()) return OrbSetup.Signal.idle(name + ": no signal", -s.spot(), 0, 0, s.atr5());
        return new OrbSetup.Signal(true, OrbSetup.Dir.PE, f("%s at %.2f", name, -s.entryRef()), -s.spot(), -s.orLow(), -s.orHigh(), s.atr5(),
                -s.entryRef(), -s.stop(), -s.target(), s.riskPts(), s.breakoutStart(), s.validUntil(), s.strengthAtr());
    }

    /** Range scalp at resistance (puts): the mirror image of rangeSupport. */
    public static OrbSetup.Signal rangeResistance(List<Ohlcv> minutes, Instant now, RangeParams p) { return flip(rangeSupport(mirror(minutes), now, p), "Range scalp: turned down at resistance"); }

    /** Fade after a rally (puts): first close back below the session average after a strong rise. The mirror image of bounce. */
    public static OrbSetup.Signal fade(List<Ohlcv> minutes, Instant now, BounceParams p) { return flip(bounce(mirror(minutes), now, p), "Fade: fell back below the average after a rally"); }

    public record RetestParams(double targetR, int startMinute, int latestEntryMinute, int lookback, double minStopAtr, double maxStopAtr) {}

    /** Breakout and retest: price closed above the lookback high, came back to test it, held, and turned up again. Calls, or puts on the mirror image. */
    public static OrbSetup.Signal retest(List<Ohlcv> minutes, Instant now, RetestParams p) {
        var up = retestUp(minutes, now, p);
        if (up.active()) return up;
        var down = retestUp(mirror(minutes), now, p);
        return down.active() ? flip(down, "Breakdown and retest: held below the broken low") : up;
    }

    private static OrbSetup.Signal retestUp(List<Ohlcv> minutes, Instant now, RetestParams p) {
        LocalDate today = Candles.day(now);
        var done = completed(minutes, now);
        var t = Candles.forDay(done, today);
        int s = t.size(), n = done.size();
        double spot = s == 0 ? Double.NaN : t.get(s - 1).close();
        if (!Candles.isSession(now)) return idle("Market closed", spot);
        if (Candles.minuteOfDay(now) < p.startMinute() || s < p.lookback() + 17 || n < 60) return idle("Waiting for enough candles", spot);
        Ohlcv last = t.get(s - 1), prev = t.get(s - 2);
        if (Candles.minuteOfDay(last.time()) + 1 > p.latestEntryMinute()) return idle("Too late for a new entry", spot);
        double atr = Candles.averageRange(done.subList(Math.max(0, n - 15), n - 1), 14);
        if (!(atr > 0)) return idle("1-minute range is zero", spot);
        double level = -Double.MAX_VALUE; // the high before the last 15 minutes: the breakout and its retest both happen after it
        for (int i = s - 16 - p.lookback(); i < s - 16; i++) level = Math.max(level, t.get(i).high());
        int broke = -1;
        for (int i = s - 16; i < s - 2; i++) if (t.get(i).close() > level + 0.3 * atr) { broke = i; break; }
        if (broke < 0) return idle("No breakout to retest", spot);
        double low = Double.MAX_VALUE; boolean failed = false;
        for (int i = broke + 1; i < s; i++) { low = Math.min(low, t.get(i).low()); if (t.get(i).close() < level - 0.5 * atr) failed = true; }
        if (failed) return idle("The breakout failed", spot);
        if (low > level + 0.4 * atr) return idle("Waiting for a retest of the broken level", spot);
        boolean turn = last.close() > last.open() && last.close() > prev.high() && last.close() > level + 0.1 * atr;
        if (!turn) return idle("At the broken level, waiting for the turn", spot);
        if (last.close() > level + 2.0 * atr) return idle("Already too far from the broken level", spot);
        if (trend5(Candles.aggregate(done, 5, now)) <= 0) return idle("The 5-minute trend does not agree", spot);
        double entry = last.close(), stop = Math.min(low, level) - 0.2 * atr, risk = entry - stop;
        if (risk > p.maxStopAtr() * atr) return idle("The stop would be too wide", spot);
        if (risk < p.minStopAtr() * atr) { risk = p.minStopAtr() * atr; stop = entry - risk; }
        return signal(OrbSetup.Dir.CE, f("Breakout and retest: held above the broken high %.2f", level), spot, level, level, atr, entry, stop, p.targetR(), last.time(), 1);
    }

    // ------------------------------------------------------------------ Previous-day high/low break (5-minute)
    public static OrbSetup.Signal previousDayBreak(List<Ohlcv> minutes, List<Ohlcv> dailyBefore, Instant now, BreakParams p) {
        LocalDate today = Candles.day(now);
        var done = completed(minutes, now);
        var five = Candles.aggregate(done, 5, now);
        var t5 = Candles.forDay(five, today);
        double spot = t5.isEmpty() ? Double.NaN : t5.get(t5.size() - 1).close();
        if (!Candles.isSession(now)) return idle("Market closed", spot);
        if (dailyBefore.isEmpty()) return idle("No previous day", spot);
        Ohlcv pd = dailyBefore.get(dailyBefore.size() - 1);
        if (Candles.minuteOfDay(now) < p.startMinute() || t5.size() < 2) return idle(f("Watching yesterday's high %.2f / low %.2f", pd.high(), pd.low()), spot);
        Ohlcv last = t5.get(t5.size() - 1), prev = t5.get(t5.size() - 2);
        if (Candles.minuteOfDay(last.time()) + 5 > p.latestEntryMinute()) return idle("After " + OrbSetup.hhmm(p.latestEntryMinute()) + ": no new entries", spot);
        double atr = Candles.averageRange(five.subList(Math.max(0, five.size() - 21), five.size() - 1), 20);
        if (!(atr > 0)) return idle("5-minute range is zero", spot);
        double hi = pd.high() + p.bufferAtr() * atr, lo = pd.low() - p.bufferAtr() * atr;
        int tr = trend5(five);
        OrbSetup.Dir dir = null;
        if (last.close() > hi && prev.close() <= hi) dir = OrbSetup.Dir.CE;
        else if (last.close() < lo && prev.close() >= lo) dir = OrbSetup.Dir.PE;
        if (dir == null) return idle(f("Between yesterday's low %.2f and high %.2f (or already beyond)", pd.low(), pd.high()), spot);
        if ((dir == OrbSetup.Dir.CE && tr < 0) || (dir == OrbSetup.Dir.PE && tr > 0)) return idle("Broke yesterday's level against the 5-minute trend", spot);
        double entry = last.close();
        double stop = dir == OrbSetup.Dir.CE ? last.low() : last.high();
        double risk = Math.abs(entry - stop);
        if (risk > p.maxStopAtr() * atr) return idle("Breakout candle too long for a sensible stop", spot);
        if (risk < p.minStopAtr() * atr) { risk = p.minStopAtr() * atr; stop = dir == OrbSetup.Dir.CE ? entry - risk : entry + risk; }
        return signal(dir, f("Broke yesterday's %s %.2f", dir == OrbSetup.Dir.CE ? "high" : "low", dir == OrbSetup.Dir.CE ? pd.high() : pd.low()),
                spot, pd.high(), pd.low(), atr, entry, stop, p.targetR(), last.time(), 5);
    }

    // ------------------------------------------------------------------ Gap reversal (5-minute)
    public static OrbSetup.Signal gapReversal(List<Ohlcv> minutes, List<Ohlcv> dailyBefore, Instant now, GapParams p) {
        LocalDate today = Candles.day(now);
        var done = completed(minutes, now);
        var t = Candles.forDay(done, today);
        var five = Candles.aggregate(done, 5, now);
        var t5 = Candles.forDay(five, today);
        double spot = t.isEmpty() ? Double.NaN : t.get(t.size() - 1).close();
        if (!Candles.isSession(now)) return idle("Market closed", spot);
        if (dailyBefore.isEmpty() || t.isEmpty()) return idle("No previous close", spot);
        double prevClose = dailyBefore.get(dailyBefore.size() - 1).close();
        double open = t.get(0).open();
        double gap = (open - prevClose) / prevClose * 100;
        if (Math.abs(gap) < p.minGapPct()) return idle(f("Gap %.2f%% (need %.2f%%)", gap, p.minGapPct()), spot);
        int orEnd = Candles.OPEN_MIN + p.orMinutes();
        if (Candles.minuteOfDay(now) < orEnd + 5 || t5.size() < p.orMinutes() / 5 + 2) return idle(f("Gap %.2f%%: waiting for the opening range", gap), spot);
        double orHigh = -Double.MAX_VALUE, orLow = Double.MAX_VALUE;
        for (Ohlcv b : t) if (Candles.minuteOfDay(b.time()) < orEnd) { orHigh = Math.max(orHigh, b.high()); orLow = Math.min(orLow, b.low()); }
        Ohlcv last = t5.get(t5.size() - 1), prev = t5.get(t5.size() - 2);
        if (Candles.minuteOfDay(last.time()) + 5 > p.latestEntryMinute()) return idle("After " + OrbSetup.hhmm(p.latestEntryMinute()) + ": no new entries", spot);
        double atr = Candles.averageRange(five.subList(Math.max(0, five.size() - 21), five.size() - 1), 20);
        if (!(atr > 0)) return idle("5-minute range is zero", spot);
        boolean gapUp = gap > 0;
        boolean trigger = gapUp ? last.close() < orLow && prev.close() >= orLow : last.close() > orHigh && prev.close() <= orHigh;
        if (!trigger) return idle(f("Gap %s %.2f%%: waiting for a close back through the opening range", gapUp ? "up" : "down", gap), spot);
        double entry = last.close();
        double stop = gapUp ? orHigh : orLow;
        double risk = Math.abs(entry - stop);
        if (risk > p.maxStopAtr() * atr) return idle("Opening range too wide for the stop", spot);
        double room = gapUp ? entry - prevClose : prevClose - entry;
        if (room < p.targetR() * risk) return idle(f("Only %.1fx the risk left to yesterday's close", room / Math.max(risk, 1e-9)), spot);
        return signal(gapUp ? OrbSetup.Dir.PE : OrbSetup.Dir.CE, f("Gap %s %.2f%% reversing through the opening range; aiming at yesterday's close %.2f", gapUp ? "up" : "down", gap, prevClose),
                spot, orHigh, orLow, atr, entry, stop, p.targetR(), last.time(), 5);
    }
}
