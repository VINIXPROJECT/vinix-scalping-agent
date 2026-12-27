package com.marketai.strategy;

import com.marketai.audit.Candles;
import com.marketai.audit.Ohlcv;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ScalpTest {
    static final LocalDate TODAY = LocalDate.of(2026, 12, 17);

    static Ohlcv bar(LocalDate d, int minute, double o, double h, double l, double c, double v) {
        return new Ohlcv(d.atTime(minute / 60, minute % 60).atZone(Candles.IST).toInstant(), o, h, l, c, v, 0);
    }

    /**
     * Yesterday drifting up; today 45 minutes oscillating gently higher (VWAP about 513.5), a 5-minute base
     * at 514.0-514.6 from 10:00, then the 10:05 candle closes at 515.0 on breakoutVolume. After that the price
     * keeps rising by riseAfter per minute until endMinute.
     */
    static List<Ohlcv> day(LocalDate d, double volume, double breakoutVolume, int endMinute, double riseAfter) {
        var out = new ArrayList<Ohlcv>();
        double prev = 512;
        for (int i = 0, m = Candles.OPEN_MIN; m < 10 * 60; i++, m++) {
            double c = 513 + i * 0.02 + 0.6 * Math.sin(i);
            out.add(bar(d, m, prev, Math.max(prev, c) + 0.1, Math.min(prev, c) - 0.1, c, volume));
            prev = c;
        }
        for (int m = 10 * 60; m < 10 * 60 + 5; m++) { out.add(bar(d, m, prev, 514.6, 514.0, 514.3, volume * 0.8)); prev = 514.3; }
        out.add(bar(d, 10 * 60 + 5, 514.3, 515.1, 514.3, 515.0, breakoutVolume));
        prev = 515.0;
        for (int m = 10 * 60 + 6; m < endMinute; m++) { double c = prev + riseAfter; out.add(bar(d, m, prev, c + 0.05, prev - 0.05, c, volume)); prev = c; }
        return out;
    }

    static List<Ohlcv> history(double volume, double breakoutVolume, int endMinute) {
        var all = new ArrayList<Ohlcv>();
        LocalDate y = TODAY.minusDays(1);
        for (int i = 0, m = Candles.OPEN_MIN; m < Candles.CLOSE_MIN; i++, m++) {
            double c = 505 + i * 0.015;
            all.add(bar(y, m, c - 0.02, c + 0.1, c - 0.1, c, volume));
        }
        all.addAll(day(TODAY, volume, breakoutVolume, endMinute, 0.3));
        return all;
    }

    static Instant at(int h, int m, int s) { return ZonedDateTime.of(TODAY.atTime(h, m, s), Candles.IST).toInstant(); }

    @Test void signalsAFreshOneMinuteBreakoutAboveVwap() {
        var p = ScalpSetup.Params.defaults();
        var s = ScalpSetup.evaluate(history(1000, 3000, 10 * 60 + 6), at(10, 6, 5), p);
        assertTrue(s.active(), "expected a scalp signal: " + s.status());
        assertEquals(OrbSetup.Dir.CE, s.dir());
        assertEquals(514.6, s.orHigh(), 1e-9, "level = high of the 5-minute base");
        assertTrue(s.orLow() < 515.0, "VWAP below the price: " + s.orLow());
        assertTrue(s.stop() < 514.0 && s.stop() > 513.0, "stop just below the base: " + s.stop());
        assertEquals(1.5 * (s.entryRef() - s.stop()), s.target() - s.entryRef(), 1e-6);
        assertTrue(s.status().contains("volume"), s.status());
    }

    @Test void ignoresTheCandleStillForming() {
        var s = ScalpSetup.evaluate(history(1000, 3000, 10 * 60 + 6), at(10, 5, 30), ScalpSetup.Params.defaults());
        assertFalse(s.active(), "the 10:05 candle is not complete at 10:05:30: " + s.status());
    }

    @Test void weakVolumeAndOpeningMinutesAreSkipped() {
        var p = ScalpSetup.Params.defaults();
        var weak = ScalpSetup.evaluate(history(1000, 900, 10 * 60 + 6), at(10, 6, 5), p);
        assertFalse(weak.active());
        assertTrue(weak.status().contains("weak volume"), weak.status());
        var early = ScalpSetup.evaluate(history(1000, 3000, 9 * 60 + 20), at(9, 20, 5), p);
        assertFalse(early.active());
        assertTrue(early.status().startsWith("Scalping starts"), early.status());
    }

    @Test void indicesWithoutVolumeStillSignal() {
        var s = ScalpSetup.evaluate(history(0, 0, 10 * 60 + 6), at(10, 6, 5), ScalpSetup.Params.defaults());
        assertTrue(s.active(), "index candles have no volume; the volume rule is skipped: " + s.status());
        assertFalse(s.status().contains("volume"), s.status());
    }

    @Test void sharePlanUsesTheSignalLevelsAndNseTicks() {
        assertEquals(0.01, TradePlanner.shareTick(120), 1e-9);
        assertEquals(0.05, TradePlanner.shareTick(240), 1e-9, "near the 250 edge the coarser tick is used");
        assertEquals(0.05, TradePlanner.shareTick(515), 1e-9);
        assertEquals(0.10, TradePlanner.shareTick(1500), 1e-9);
        assertEquals(0.50, TradePlanner.shareTick(7000), 1e-9);
        assertEquals(5.00, TradePlanner.shareTick(25000), 1e-9);
        var s = ScalpSetup.evaluate(history(1000, 3000, 10 * 60 + 6), at(10, 6, 5), ScalpSetup.Params.defaults());
        var p = TradePlanner.planShares(s, "NSE_EQ|INE1", 515.05, 0.05, 5000, 250, 15, 15 * 60 + 15, at(10, 6, 5));
        assertTrue(p.ok(), p.reason());
        assertEquals(9, p.quantity(), "capital 5000 / 515.05 = 9 shares (risk allows more)");
        assertTrue(p.premiumStop() < 515.05 && p.premiumTarget() > 515.05);
        assertEquals(0, Math.round(p.premiumStop() * 100) % 5, "stop on a 0.05 tick: " + p.premiumStop());
        assertEquals(at(10, 21, 5), p.timeStop(), "15-minute time stop");
        var tooBig = TradePlanner.planShares(s, "NSE_EQ|INE1", 515.05, 0.05, 400, 250, 15, 15 * 60 + 15, at(10, 6, 5));
        assertFalse(tooBig.ok(), "one share costs more than the capital");
    }

    @Test void historyTestReplaysTheScalpRule() {
        var bars = new ArrayList<Ohlcv>();
        for (int k = 4; k >= 0; k--) bars.addAll(day(TODAY.minusDays(k), 1000, 3000, 11 * 60, 0.3));
        var p = ScalpSetup.Params.defaults();
        var r = SetupBacktester.run("NSE_EQ|INE1", bars, (c, d, n) -> ScalpSetup.evaluate(c, n, p), 1, 3, false,
                new SetupBacktester.Exec(15, 15 * 60 + 15, 0.005, 0.1), 3);
        assertTrue(r.all().trades() >= 4, "one breakout per day after the first: " + r.all().trades());
        assertTrue(r.trades().stream().allMatch(t -> t.dir() == OrbSetup.Dir.CE), "buy only");
        assertTrue(r.trades().stream().anyMatch(t -> t.exitReason().equals("Target")), "steady rise reaches the 1.5R target");
        assertTrue(r.all().avgR() > 0, "avg R " + r.all().avgR());
    }

    /** The standard history with the 10:05 breakout candle replaced. */
    static List<Ohlcv> withBreakout(double open, double high, double low, double close) {
        var all = new ArrayList<>(history(1000, 3000, 10 * 60 + 6));
        for (int k = 0; k < all.size(); k++) {
            var b = all.get(k);
            if (Candles.day(b.time()).equals(TODAY) && Candles.minuteOfDay(b.time()) == 10 * 60 + 5)
                all.set(k, new Ohlcv(b.time(), open, high, low, close, b.volume(), 0));
        }
        return all;
    }

    @Test void revisedRuleKeepsAStrongBreakoutTheOriginalAlsoTakes() {
        var p = ScalpSetup.Params.defaults();
        var h = history(1000, 3000, 10 * 60 + 6);
        assertTrue(ScalpSetup.evaluate(h, at(10, 6, 5), p).active());
        assertTrue(ScalpSetup.evaluate(h, at(10, 6, 5), p, new ScalpSetup.Filters(true, 0, 0), ScalpSetup.Extra.revised()).active());
    }

    @Test void revisedRuleSkipsABreakoutThatClosesWeakInsideItsRange() {
        var p = ScalpSetup.Params.defaults();
        var weak = withBreakout(514.3, 516.6, 514.3, 515.0); // long upper wick: closes at 30% of its range
        assertTrue(ScalpSetup.evaluate(weak, at(10, 6, 5), p).active(), "the original rule still takes it");
        var s = ScalpSetup.evaluate(weak, at(10, 6, 5), p, ScalpSetup.Filters.none(), ScalpSetup.Extra.revised());
        assertFalse(s.active());
        assertTrue(s.status().contains("closed weak"), s.status());
    }

    @Test void revisedRuleSkipsATinyBreakoutCandle() {
        var p = ScalpSetup.Params.defaults();
        var tiny = withBreakout(514.95, 515.02, 514.94, 515.0); // closes above the base but barely moves
        var s = ScalpSetup.evaluate(tiny, at(10, 6, 5), p, ScalpSetup.Filters.none(), ScalpSetup.Extra.revised());
        assertFalse(s.active());
        assertTrue(s.status().contains("small"), s.status());
    }

    @Test void extraNoneIsTheOriginalRuleExactly() {
        var p = ScalpSetup.Params.defaults();
        var h = withBreakout(514.3, 516.6, 514.3, 515.0);
        var a = ScalpSetup.evaluate(h, at(10, 6, 5), p);
        var b = ScalpSetup.evaluate(h, at(10, 6, 5), p, ScalpSetup.Filters.none(), ScalpSetup.Extra.none());
        assertEquals(a.active(), b.active());
        assertEquals(a.status(), b.status());
        assertFalse(ScalpSetup.Extra.none().on());
        assertTrue(ScalpSetup.Extra.revised().on());
    }
}
