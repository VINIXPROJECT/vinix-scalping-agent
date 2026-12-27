package com.marketai.chart;

import com.marketai.audit.Ohlcv;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ChartDataTest {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private static Instant at(LocalDate d, int h, int m) { return d.atTime(h, m).atZone(IST).toInstant(); }

    private static List<Ohlcv> day(LocalDate d, int minutes, double start, double step) {
        var out = new ArrayList<Ohlcv>();
        for (int i = 0; i < minutes; i++) {
            double o = start + i * step, c = o + step;
            out.add(new Ohlcv(at(d, 9, 15).plusSeconds(60L * i), o, Math.max(o, c) + 1, Math.min(o, c) - 1, c, 0, 0));
        }
        return out;
    }

    @Test
    void nothingToDrawWithoutCandles() {
        assertNull(ChartData.build(List.of(), List.of(), Instant.now(), Double.NaN));
        assertNull(ChartData.build(null, null, Instant.now(), Double.NaN));
    }

    @Test
    void fiveMinuteCandlesAreBuiltFromOneMinuteCandles() {
        var d = LocalDate.of(2026, 12, 21);
        var c = ChartData.build(day(d, 60, 100, 1), List.of(), at(d, 10, 30), Double.NaN);
        assertNotNull(c);
        assertEquals(12, c.bars().size());
        var b = c.bars().get(0);
        assertEquals(100.0, b.o());
        assertEquals(105.0, b.c());
        assertEquals(at(d, 9, 15).getEpochSecond(), b.t());
        assertEquals("2026-12-21", c.day());
    }

    @Test
    void incompleteCandleIsNotDrawnJustLikeTheAiSnapshot() {
        var d = LocalDate.of(2026, 12, 21);
        var c = ChartData.build(day(d, 8, 100, 1), List.of(), at(d, 9, 23), Double.NaN);
        assertEquals(1, c.bars().size());
    }

    @Test
    void emaFollowsPriceAndShortEmaLeadsInAnUptrend() {
        var d = LocalDate.of(2026, 12, 21);
        var c = ChartData.build(day(d, 120, 100, 1), List.of(), at(d, 11, 30), Double.NaN);
        var last = c.bars().get(c.bars().size() - 1);
        assertNotNull(last.ema9());
        assertNotNull(last.ema20());
        assertTrue(last.ema9() > last.ema20());
        assertTrue(last.c() > last.ema9());
    }

    @Test
    void indicesWithoutVolumeUseTheAverageOfTypicalPricesLikeTheAi() {
        var d = LocalDate.of(2026, 12, 21);
        var c = ChartData.build(day(d, 30, 100, 1), List.of(), at(d, 9, 50), Double.NaN);
        assertEquals(6, c.bars().size());
        // first 5 candles: o=100..104, c=101..105, h=c+1, l=o-1 -> typical = (c+1 + o-1 + c)/3
        double sum = 0;
        for (int i = 0; i < 5; i++) { double o = 100 + i, cl = o + 1; sum += ((cl + 1) + (o - 1) + cl) / 3.0; }
        assertEquals(Math.round(sum / 5 * 100) / 100.0, c.bars().get(0).vwap(), 0.011);
    }

    @Test
    void previousDayLevelsComeFromTheDailyCandles() {
        var d = LocalDate.of(2026, 12, 21);
        var prev = new Ohlcv(at(d.minusDays(1), 9, 15), 90, 120, 80, 95, 0, 0);
        var c = ChartData.build(day(d, 30, 100, 1), List.of(prev), at(d, 9, 50), Double.NaN);
        assertEquals(120.0, c.prevHigh());
        assertEquals(80.0, c.prevLow());
        assertEquals(95.0, c.prevClose());
        assertNotNull(c.ai().gapPct());
        assertEquals(5.26, c.ai().gapPct(), 0.01);
    }

    @Test
    void livePriceIsUsedWhenFreshOtherwiseTheLastClose() {
        var d = LocalDate.of(2026, 12, 21);
        var minutes = day(d, 30, 100, 1);
        var withTick = ChartData.build(minutes, List.of(), at(d, 9, 50), 140.5);
        assertEquals(140.5, withTick.live());
        assertEquals(140.5, withTick.ai().price());
        var noTick = ChartData.build(minutes, List.of(), at(d, 9, 50), Double.NaN);
        assertNull(noTick.live());
        assertEquals(noTick.bars().get(noTick.bars().size() - 1).c(), noTick.ai().price());
    }

    @Test
    void onlyTheLatestSessionDayIsShown() {
        var d1 = LocalDate.of(2026, 12, 18);
        var d2 = LocalDate.of(2026, 12, 21);
        var all = new ArrayList<>(day(d1, 60, 100, 1));
        all.addAll(day(d2, 30, 200, 1));
        var c = ChartData.build(all, List.of(), at(d2, 9, 50), Double.NaN);
        assertEquals(6, c.bars().size());
        assertTrue(c.bars().get(0).o() >= 200);
    }
}
