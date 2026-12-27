package com.marketai.strategy;

import com.marketai.audit.Candles;
import com.marketai.audit.Ohlcv;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntToDoubleFunction;

import static org.junit.jupiter.api.Assertions.*;

class StrategyTest {
    static final LocalDate TODAY = LocalDate.of(2026, 12, 17);

    /** One session of minute bars; price(i) is the close of minute i after 09:15. */
    static List<Ohlcv> day(LocalDate d, int endMinute, IntToDoubleFunction price, double wick) {
        var out = new ArrayList<Ohlcv>();
        double prev = price.applyAsDouble(0);
        for (int m = Candles.OPEN_MIN, i = 0; m < endMinute; m++, i++) {
            double c = price.applyAsDouble(i);
            Instant t = d.atTime(m / 60, m % 60).atZone(Candles.IST).toInstant();
            out.add(new Ohlcv(t, prev, Math.max(prev, c) + wick, Math.min(prev, c) - wick, c, 100, 0));
            prev = c;
        }
        return out;
    }

    static List<Ohlcv> dailies(int n) {
        var out = new ArrayList<Ohlcv>();
        for (int i = 0; i < n; i++) {
            double c = 25500 + i * 20;
            out.add(new Ohlcv(TODAY.minusDays(n - i).atStartOfDay(Candles.IST).toInstant(), c - 50, c + 100, c - 100, c, 0, 0));
        }
        return out;
    }

    /** Yesterday trending up, today a quiet 15-minute range 25960-26000, then a breakout at 09:30-09:35. */
    static List<Ohlcv> breakoutMinutes(int endMinute) {
        var all = new ArrayList<Ohlcv>(day(TODAY.minusDays(1), Candles.CLOSE_MIN, i -> 25800 + i * 0.4 + 8 * Math.sin(i / 2.0), 1));
        all.addAll(day(TODAY, endMinute, i -> i < 15 ? 25980 + ((i % 4) - 1.5) * 12 : 25985 + (i - 14) * 5.0, 1));
        return all;
    }

    static Instant at(int h, int m, int s) { return ZonedDateTime.of(TODAY.atTime(h, m, s), Candles.IST).toInstant(); }

    @Test void buildsRangeThenSignalsTheBreakout() {
        var p = OrbSetup.Params.defaults();
        var early = OrbSetup.evaluate(breakoutMinutes(9 * 60 + 25), dailies(20), at(9, 25, 30), p);
        assertFalse(early.active(), "no signal while the range is forming");
        assertTrue(early.status().startsWith("Building the opening range"), early.status());

        var s = OrbSetup.evaluate(breakoutMinutes(9 * 60 + 35), dailies(20), at(9, 35, 5), p);
        assertTrue(s.active(), "expected a breakout: " + s.status());
        assertEquals(OrbSetup.Dir.CE, s.dir());
        assertTrue(s.orHigh() > 25990 && s.orHigh() < 26010, "range high " + s.orHigh());
        assertTrue(s.stop() < s.entryRef() && s.target() > s.entryRef(), "levels");
        assertEquals(2.0, (s.target() - s.entryRef()) / s.riskPts(), 1e-9);
        assertTrue(s.riskPts() >= 0.5 * s.atr5() - 1e-9 && s.riskPts() <= 2.0 * s.atr5() + 1e-9, "risk within ATR clamp");

        var later = OrbSetup.evaluate(breakoutMinutes(9 * 60 + 45), dailies(20), at(9, 45, 5), p);
        assertFalse(later.active(), "a breakout is only signalled once");
        assertTrue(later.status().startsWith("Above the range high"), later.status());
    }

    @Test void rejectsWideRangesAndCountertrendBreakouts() {
        var p = OrbSetup.Params.defaults();
        var tinyDays = new ArrayList<Ohlcv>();
        for (int i = 0; i < 20; i++) tinyDays.add(new Ohlcv(TODAY.minusDays(20 - i).atStartOfDay(Candles.IST).toInstant(), 0, 26030, 25990, 26000, 0, 0));
        var wide = OrbSetup.evaluate(breakoutMinutes(9 * 60 + 35), tinyDays, at(9, 35, 5), p);
        assertFalse(wide.active());
        assertTrue(wide.status().startsWith("Opening range too wide"), wide.status());

        var down = new ArrayList<Ohlcv>(day(TODAY.minusDays(1), Candles.CLOSE_MIN, i -> 26500 - i * 1.2, 1));
        down.addAll(day(TODAY, 9 * 60 + 35, i -> i < 15 ? 25980 + ((i % 4) - 1.5) * 12 : 25985 + (i - 14) * 9.0, 1));
        var counter = OrbSetup.evaluate(down, dailies(20), at(9, 35, 5), p);
        assertFalse(counter.active());
        assertTrue(counter.status().contains("trend is down"), counter.status());
    }

    @Test void picksDeltaNearHalfAndSkipsExpiryDay() {
        var c = List.of(
                new OptionPicker.Candidate("a", "NIFTY 26000 CE", "CE", TODAY, 26000, 75, 110, 110.5, 0.52, 1000),
                new OptionPicker.Candidate("b", "NIFTY 26000 CE", "CE", TODAY.plusDays(7), 26000, 75, 140, 140.6, 0.51, 1000),
                new OptionPicker.Candidate("c", "NIFTY 26200 CE", "CE", TODAY.plusDays(7), 26200, 75, 60, 60.3, 0.30, 1000),
                new OptionPicker.Candidate("d", "NIFTY 26050 CE", "CE", TODAY.plusDays(7), 26050, 75, 115, 118, 0.45, 1000),
                new OptionPicker.Candidate("e", "NIFTY 26000 PE", "PE", TODAY.plusDays(7), 26000, 75, 120, 120.4, -0.49, 1000));
        var pick = OptionPicker.pick(c, OrbSetup.Dir.CE, TODAY, 0.40, 0.60, 1.0, true);
        assertEquals("b", pick.chosen().key());
        assertEquals("Expires today (avoided)", pick.reasons().get("a"));
        assertTrue(pick.reasons().get("c").startsWith("Delta 0.30"), pick.reasons().get("c"));
        assertTrue(pick.reasons().get("d").startsWith("Spread"), pick.reasons().get("d"));
        assertEquals("a", OptionPicker.pick(c, OrbSetup.Dir.CE, TODAY, 0.40, 0.60, 1.0, false).chosen().key(), "expiry day allowed when configured");
    }

    @Test void sizesFromTheRealStopDistance() {
        var s = new OrbSetup.Signal(true, OrbSetup.Dir.CE, "x", 26020, 26000, 25960, 30, 26020, 26000, 26060, 20, at(9, 30, 0), at(9, 40, 0), 0.5);
        var c = new OptionPicker.Candidate("b", "NIFTY 26000 CE", "CE", TODAY.plusDays(7), 26000, 75, 140, 140.6, 0.5, 1000);
        var plan = TradePlanner.plan(s, c, 0.05, 20000, 1000, 1.25, 60, 15 * 60 + 15, at(9, 35, 30));
        assertTrue(plan.ok(), plan.reason());
        assertEquals(128.1, plan.premiumStop(), 1e-9);   // 140.6 - 0.5*20*1.25 = 128.1
        assertEquals(160.6, plan.premiumTarget(), 1e-9); // 140.6 + 0.5*40
        assertEquals(75, plan.quantity());               // 1 lot risks 937.5 <= 1000; 2 lots would not
        assertEquals(at(10, 35, 30), plan.timeStop());
        var poor = TradePlanner.plan(s, c, 0.05, 20000, 500, 1.25, 60, 15 * 60 + 15, at(9, 35, 30));
        assertFalse(poor.ok());
        assertTrue(poor.reason().startsWith("One lot risks INR 938"), poor.reason());
    }

    @Test void backtestReplaysTheRuleAndScoresInR() {
        var minutes = new ArrayList<Ohlcv>();
        LocalDate d = LocalDate.of(2026, 10, 1);
        int sessions = 0;
        double base = 25000;
        while (sessions < 30) {
            if (d.getDayOfWeek().getValue() <= 5) {
                final double b0 = base;
                final boolean trend = sessions % 2 == 0;
                minutes.addAll(day(d, Candles.CLOSE_MIN, i -> i < 15 ? b0 + ((i % 4) - 1.5) * 12 : trend ? b0 + 5 + (i - 14) * 0.9 : b0 + 25 * Math.sin((i - 14) / 6.0), 1));
                base += trend ? 300 : 0;
                sessions++;
            }
            d = d.plusDays(1);
        }
        var e = new SetupBacktester.Exec(60, 15 * 60 + 15, 0.005, 1.6);
        var r = SetupBacktester.run("NSE_INDEX|Nifty 50", minutes, OrbSetup.Params.defaults(), e, 30);
        assertEquals(30, r.sessions());
        assertTrue(r.all().trades() > 0, "expected trades, got none");
        for (var t : r.trades()) {
            assertTrue(t.entryTime().isAfter(t.day().atTime(9, 34).atZone(Candles.IST).toInstant()), "entry after the range " + t.entryTime());
            assertTrue(Math.abs(t.r() - t.rNet() - 1.6 / Math.abs(t.entry() - t.stop())) < 1e-9, "cost applied in R");
            assertTrue(t.r() >= -1.5 && t.r() <= 2.5, "R bounded by stop/target: " + t.r());
        }
        assertTrue(r.byDayType().containsKey("Trend day") && r.byDayType().containsKey("Range day"));
        String expected = r.all().trades() < 30 ? "WARN" : r.all().avgR() <= 0 ? "BLOCK" : (r.outOfSample().trades() >= 10 && r.outOfSample().avgR() <= 0) ? "WARN" : "PASS";
        assertEquals(expected, r.verdict(), "verdict follows the rules: " + r.verdictReason());
        assertTrue(r.byDayType().get("Trend day").avgR() > r.byDayType().get("Range day").avgR(),
                "breakouts should do better on trend days: trend " + r.byDayType().get("Trend day") + " range " + r.byDayType().get("Range day"));
        System.out.println("  backtest sample: " + r.all() + " | " + r.verdict() + ": " + r.verdictReason());
    }
}
