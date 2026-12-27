package com.marketai.strategy;

import com.marketai.audit.Candles;
import com.marketai.audit.Ohlcv;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MoreSetupsTest {
    static final LocalDate Y = LocalDate.of(2026, 12, 16), T = LocalDate.of(2026, 12, 17);

    static Ohlcv bar(LocalDate d, int m, double o, double c, double wick) {
        return new Ohlcv(d.atTime(m / 60, m % 60).atZone(Candles.IST).toInstant(), o, Math.max(o, c) + wick, Math.min(o, c) - wick, c, 0, 0);
    }

    /** Yesterday: steady rise from 'from' to 'to'. */
    static List<Ohlcv> yesterday(double from, double to) {
        var out = new ArrayList<Ohlcv>(); int n = Candles.CLOSE_MIN - Candles.OPEN_MIN; double px = from;
        for (int i = 0; i < n; i++) { double c = from + (to - from) * (i + 1) / n; out.add(bar(Y, Candles.OPEN_MIN + i, px, c, 0.15)); px = c; }
        return out;
    }

    static Ohlcv daily(List<Ohlcv> day) {
        double h = -1e9, l = 1e9; for (Ohlcv b : day) { h = Math.max(h, b.high()); l = Math.min(l, b.low()); }
        return new Ohlcv(day.get(0).time(), day.get(0).open(), h, l, day.get(day.size() - 1).close(), 0, 0);
    }

    static Instant after(Ohlcv b) { return b.time().plusSeconds(61); }

    @Test void previousDayHighBreakSignalsCallOnce() {
        var y = yesterday(95, 100);
        var all = new ArrayList<>(y); double px = 98.25;
        for (int m = Candles.OPEN_MIN; m < 9 * 60 + 45; m++) { double c = px + 0.05; all.add(bar(T, m, px, c, 0.05)); px = c; } // to ~99.75
        for (int m = 9 * 60 + 45; m < 9 * 60 + 50; m++) { double c = px + 0.09; all.add(bar(T, m, px, c, 0.05)); px = c; }    // closes ~100.2, above yesterday's high 100.15
        var p = new MoreSetups.BreakParams(2.0, 9 * 60 + 30, 14 * 60 + 30, 0.10, 0.5, 2.0);
        var s = MoreSetups.previousDayBreak(all, List.of(daily(y)), after(all.get(all.size() - 1)), p);
        assertTrue(s.active(), s.status());
        assertEquals(OrbSetup.Dir.CE, s.dir());
        assertTrue(s.stop() < s.entryRef() && s.target() > s.entryRef());
        assertEquals(2.0 * s.riskPts(), s.target() - s.entryRef(), 1e-6);
        double c = px + 0.05; all.add(bar(T, 9 * 60 + 50, px, c, 0.05));
        for (int m = 9 * 60 + 51; m < 9 * 60 + 55; m++) { all.add(bar(T, m, c, c + 0.02, 0.05)); c += 0.02; }
        assertFalse(MoreSetups.previousDayBreak(all, List.of(daily(y)), after(all.get(all.size() - 1)), p).active(), "only the first close beyond the level");
    }

    @Test void gapUpThatFailsSignalsPutTowardYesterdaysClose() {
        var y = yesterday(98, 100);
        var all = new ArrayList<>(y); double px = 102;                                         // gap up 2%
        for (int m = Candles.OPEN_MIN; m < 9 * 60 + 30; m++) { double c = px + (m % 2 == 0 ? 0.1 : -0.1); all.add(bar(T, m, px, c, 0.05)); px = c; }
        for (int m = 9 * 60 + 30; m < 9 * 60 + 35; m++) all.add(bar(T, m, px, px, 0.02)); // quiet, stays inside the range
        for (int m = 9 * 60 + 35; m < 9 * 60 + 40; m++) { double c = px - 0.08; all.add(bar(T, m, px, c, 0.05)); px = c; } // breaks the range low
        var p = new MoreSetups.GapParams(1.5, 0.4, 15, 13 * 60 + 30, 2.5);
        var s = MoreSetups.gapReversal(all, List.of(daily(y)), after(all.get(all.size() - 1)), p);
        assertTrue(s.active(), s.status());
        assertEquals(OrbSetup.Dir.PE, s.dir());
        assertTrue(s.stop() > s.entryRef() && s.target() < s.entryRef() && s.target() >= 100.0, "target stays above yesterday's close: " + s.target());
        var small = new MoreSetups.GapParams(1.5, 3.0, 15, 13 * 60 + 30, 2.5);
        assertFalse(MoreSetups.gapReversal(all, List.of(daily(y)), after(all.get(all.size() - 1)), small).active(), "2% gap is below a 3% minimum");
    }

    @Test void vwapPullbackInUptrendSignalsCall() {
        var all = new ArrayList<>(yesterday(99, 100));
        double px = 100; int m = Candles.OPEN_MIN;
        for (; m < 10 * 60 + 15; m++) { double c = px + 0.05; all.add(bar(T, m, px, c, 0.05)); px = c; }       // rise to ~103
        var p = new MoreSetups.VwapParams(2.0, 9 * 60 + 45, 14 * 60 + 30, 1.5, 0.8, 3.0);
        OrbSetup.Signal found = null;
        for (; m < 11 * 60 + 30 && found == null; m++) {
            double vwap = ScalpSetup.sessionVwap(Candles.forDay(all, T));
            boolean atVwap = px - 0.05 - 0.05 <= vwap + 0.02;
            double c = atVwap ? px + 0.12 : px - 0.06;                                                 // pull back, then turn up
            all.add(bar(T, m, px, c, 0.05)); px = c;
            var s = MoreSetups.vwapPullback(all, after(all.get(all.size() - 1)), p);
            if (s.active()) found = s;
        }
        assertNotNull(found, "expected a VWAP pullback signal");
        assertEquals(OrbSetup.Dir.CE, found.dir());
        assertTrue(found.stop() < found.entryRef() && found.target() > found.entryRef());
    }

    /** A day that falls steadily, then bounces: 'fall' candles down, then 'rise' candles up. Returns the candles, ending at the last one. */
    static List<Ohlcv> fallThenBounce(int fall, int rise, double drop, double up) {
        var y = yesterday(95, 100);
        var all = new ArrayList<>(y); double px = 100;
        for (int i = 0; i < fall; i++) { double c = px - drop; all.add(bar(T, Candles.OPEN_MIN + i, px, c, 0.03)); px = c; }
        for (int i = 0; i < rise; i++) { double c = px + up; all.add(bar(T, Candles.OPEN_MIN + fall + i, px, c, 0.03)); px = c; }
        return all;
    }

    @Test void bounceSignalsACallWhenPriceReclaimsVwapAfterAFall() {
        var p = new MoreSetups.BounceParams(1.5, 9 * 60 + 45, 14 * 60 + 30, 6, 0.8, 10.0);
        OrbSetup.Signal found = null;
        for (int rise = 1; rise <= 12 && found == null; rise++) {
            var all = fallThenBounce(40, rise, 0.10, 0.40);
            var s = MoreSetups.bounce(all, after(all.get(all.size() - 1)), p);
            if (s.active()) found = s;
        }
        assertNotNull(found, "expected a bounce signal");
        assertEquals(OrbSetup.Dir.CE, found.dir());
        assertTrue(found.stop() < found.entryRef() && found.target() > found.entryRef());
        assertEquals(1.5 * found.riskPts(), found.target() - found.entryRef(), 1e-6);
    }

    @Test void bounceNeedsADeepFallAndAReclaim() {
        var p = new MoreSetups.BounceParams(1.5, 9 * 60 + 45, 14 * 60 + 30, 6, 0.8, 10.0);
        var flat = fallThenBounce(40, 0, 0.0, 0.0);                      // never fell
        assertFalse(MoreSetups.bounce(flat, after(flat.get(flat.size() - 1)), p).active(), "no fall, no bounce");
        var falling = fallThenBounce(40, 0, 0.10, 0.0);                  // still falling: below VWAP
        assertFalse(MoreSetups.bounce(falling, after(falling.get(falling.size() - 1)), p).active(), "still below VWAP");
    }

    /** A sideways day: price swings between about 100 and 102 in a triangle wave (10 candles per cycle), 'n' candles. */
    static List<Ohlcv> sideways(int n) {
        var all = new ArrayList<>(yesterday(95, 101)); double px = 101; double step = -0.4;
        for (int i = 0; i < n; i++) {
            double c = px + step;
            if (c <= 100.0) step = 0.4; else if (c >= 102.0) step = -0.4;
            all.add(bar(T, Candles.OPEN_MIN + i, px, c, 0.03)); px = c;
        }
        return all;
    }

    @Test void rangeScalpBuysACallWhenPriceTurnsUpAtSupport() {
        var p = new MoreSetups.RangeParams(1.0, 10 * 60, 14 * 60 + 30, 30, 2, 4, 15, 0.5);
        OrbSetup.Signal found = null; double hi = 0;
        for (int n = 60; n <= 130 && found == null; n++) {
            var all = sideways(n);
            var s = MoreSetups.rangeSupport(all, after(all.get(all.size() - 1)), p);
            if (s.active()) found = s;
        }
        assertNotNull(found, "expected a range signal on a sideways day");
        assertEquals(OrbSetup.Dir.CE, found.dir(), "calls only");
        assertTrue(found.stop() < found.entryRef() && found.target() > found.entryRef());
        assertTrue(found.target() <= found.orLow() + 2.2, "the target stays inside the range: " + found.target());
    }

    @Test void rangeScalpStaysOutOfATrend() {
        var p = new MoreSetups.RangeParams(1.0, 10 * 60, 14 * 60 + 30, 30, 2, 4, 15, 0.5);
        var all = new ArrayList<>(yesterday(95, 101)); double px = 101;
        for (int i = 0; i < 90; i++) { double c = px + 0.15; all.add(bar(T, Candles.OPEN_MIN + i, px, c, 0.03)); px = c; }
        for (int k = 60; k <= all.size(); k++) {
            var cut = all.subList(0, k);
            assertFalse(MoreSetups.rangeSupport(cut, after(cut.get(cut.size() - 1)), p).active(), "a steady climb is not a range");
        }
    }

    @Test void gridHasAllSevenRuleTypes() {
        var fam = new java.util.HashSet<String>();
        for (var v : StrategyFinder.GRID) fam.add(v.family());
        assertEquals(java.util.Set.of("scalp", "orb", "vwap", "pdbreak", "gap", "bounce", "range"), fam);
        assertEquals(90, StrategyFinder.GRID.size());
        assertTrue(StrategyFinder.variant("range-l30-t1.0").callsOnly(), "range scalp buys calls only");
        assertTrue(StrategyFinder.variant("bounce-d6-t1.5").callsOnly(), "bounce buys calls only");
    }

    @Test void aRallyThatFailsSignalsAPut() {
        var p = new MoreSetups.BounceParams(1.5, 9 * 60 + 45, 14 * 60 + 30, 6, 0.8, 10.0);
        OrbSetup.Signal found = null;
        for (int fall = 1; fall <= 12 && found == null; fall++) {
            var all = fallThenBounce(40, fall, -0.10, -0.40); // rises, then drops
            var s = MoreSetups.fade(all, after(all.get(all.size() - 1)), p);
            if (s.active()) found = s;
        }
        assertNotNull(found, "expected a fade signal");
        assertEquals(OrbSetup.Dir.PE, found.dir());
        assertTrue(found.entryRef() > 90 && found.stop() > found.entryRef() && found.target() < found.entryRef(), "real, positive prices the right way round: " + found);
        assertEquals(1.5 * found.riskPts(), found.entryRef() - found.target(), 1e-6);
    }

    @Test void rangeResistanceBuysAPutAtTheTopOnly() {
        var p = new MoreSetups.RangeParams(1.0, 10 * 60, 14 * 60 + 30, 30, 2, 4, 15, 0.5);
        OrbSetup.Signal found = null;
        for (int n = 60; n <= 130 && found == null; n++) {
            var all = sideways(n);
            var s = MoreSetups.rangeResistance(all, after(all.get(all.size() - 1)), p);
            if (s.active()) { found = s; assertFalse(MoreSetups.rangeSupport(all, after(all.get(all.size() - 1)), p).active()); }
        }
        assertNotNull(found, "expected a signal at the top of the range");
        assertEquals(OrbSetup.Dir.PE, found.dir());
        assertTrue(found.entryRef() > 101 && found.stop() > found.entryRef() && found.target() < found.entryRef(), found.toString());
    }

    /** Quiet, then a break up, a pullback to the broken level and a turn up. sign -1 gives the falling version. */
    static List<Ohlcv> breakAndRetest(int sign) {
        var all = new ArrayList<>(yesterday(100 - sign * 5, 100)); double px = 100; int m = Candles.OPEN_MIN;
        double[] path = new double[72];
        for (int i = 0; i < 58; i++) path[i] = 100 + (i % 2 == 0 ? 0.1 : -0.1) + i * 0.004 * 1;
        double[] tail = {100.6, 101.0, 101.3, 101.5, 101.4, 101.2, 101.0, 100.8, 100.65, 100.55, 100.5, 100.5, 100.48, 100.9};
        for (int i = 0; i < 14; i++) path[58 + i] = tail[i];
        for (double v : path) { double c = 100 + sign * (v - 100); all.add(bar(T, m++, px, c, 0.05)); px = c; }
        return all;
    }

    @Test void breakoutAndRetestWorksBothWays() {
        var p = new MoreSetups.RetestParams(1.5, 9 * 60 + 50, 14 * 60 + 30, 20, 0.8, 3.0);
        var up = breakAndRetest(1); var s = MoreSetups.retest(up, after(up.get(up.size() - 1)), p);
        assertTrue(s.active(), s.status()); assertEquals(OrbSetup.Dir.CE, s.dir()); assertTrue(s.stop() < s.entryRef() && s.target() > s.entryRef());
        var dn = breakAndRetest(-1); var d = MoreSetups.retest(dn, after(dn.get(dn.size() - 1)), p);
        assertTrue(d.active(), d.status()); assertEquals(OrbSetup.Dir.PE, d.dir()); assertTrue(d.stop() > d.entryRef() && d.target() < d.entryRef());
        var early = up.subList(0, up.size() - 3);
        assertFalse(MoreSetups.retest(early, after(early.get(early.size() - 1)), p).active(), "no turn yet");
    }
}
