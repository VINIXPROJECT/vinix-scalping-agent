package com.marketai.strategy;

import com.marketai.audit.Candles;
import com.marketai.audit.Ohlcv;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ScalpIndicatorsTest {
    static final LocalDate TODAY = LocalDate.of(2026, 12, 17), YEST = LocalDate.of(2026, 12, 16);

    static Ohlcv bar(LocalDate d, int minute, double o, double h, double l, double c) {
        return new Ohlcv(d.atTime(minute / 60, minute % 60).atZone(Candles.IST).toInstant(), o, h, l, c, 0, 0);
    }

    /** Yesterday flat near 100, today flat near 100 until 10:30, a pullback, then optional strong green candle. */
    static List<Ohlcv> series(boolean strongFinish) {
        var out = new ArrayList<Ohlcv>();
        double p = 100;
        for (int m = Candles.OPEN_MIN; m < 15 * 60 + 25; m++) { double c = 100 + 0.2 * Math.sin(m / 3.0); out.add(bar(YEST, m, p, Math.max(p, c) + 0.1, Math.min(p, c) - 0.1, c)); p = c; }
        for (int m = Candles.OPEN_MIN; m < 10 * 60 + 30; m++) { double c = 100.3 + 0.15 * Math.sin(m / 3.0) + (m - Candles.OPEN_MIN) * 0.002; out.add(bar(TODAY, m, p, Math.max(p, c) + 0.1, Math.min(p, c) - 0.1, c)); p = c; }
        if (strongFinish) out.add(bar(TODAY, 10 * 60 + 30, p, p + 1.6, p - 0.05, p + 1.5));
        else out.add(bar(TODAY, 10 * 60 + 30, p, p + 0.05, p - 0.05, p));
        return out;
    }

    static Instant at(int minute) { return TODAY.atTime(minute / 60, minute % 60).atZone(Candles.IST).toInstant(); }

    static List<Ohlcv> daily() {
        return List.of(new Ohlcv(YEST.atStartOfDay(Candles.IST).toInstant(), 99.5, 101, 99, 100, 0, 0));
    }

    @Test void notEnoughDataGivesNull() {
        assertNull(ScalpIndicators.build("NIFTY", series(false).subList(0, 40), daily(), at(10 * 60 + 5), Double.NaN));
    }

    @Test void snapshotHasTheIndicatorsTheAiNeeds() {
        var s = ScalpIndicators.build("NIFTY", series(false), daily(), at(10 * 60 + 40), Double.NaN);
        assertNotNull(s);
        for (String k : List.of("price", "range1m", "range5m", "ema9_1m", "ema21_1m", "dema9_1m", "vwap", "vwapSlopeRanges10bars", "priceVsVwapInRanges", "trend5m", "last30x1mOHLC", "dayHigh", "prevHigh", "openingRangeHigh", "recentHigh20m", "lastCandle", "events"))
            assertTrue(s.data().containsKey(k), k);
        assertEquals(30, ((List<?>) s.data().get("last30x1mOHLC")).size());
        assertTrue(s.range1() > 0 && s.range5() > 0);
    }

    @Test void vwapStartsAt0945() {
        var all = series(false);
        // yesterday has 370 candles; today's candles to 09:47 are the next 33 (only 3 of them at or after 09:45)
        var early = ScalpIndicators.build("NIFTY", all.subList(0, 370 + 33), daily(), at(9 * 60 + 48), Double.NaN);
        assertNotNull(early);
        assertTrue(early.data().get("vwap") instanceof String);
        assertFalse(early.data().containsKey("priceVsVwapInRanges"));
        var later = ScalpIndicators.build("NIFTY", all.subList(0, 370 + 45), daily(), at(10 * 60), Double.NaN);
        assertNotNull(later);
        assertTrue(later.data().get("vwap") instanceof Double);
    }

    @Test void strongGreenCandleWakesTheAi() {
        var s = ScalpIndicators.build("NIFTY", series(true), daily(), at(10 * 60 + 40), Double.NaN);
        assertNotNull(s);
        assertTrue(s.events().contains("strong green candle"), s.events().toString());
        assertTrue(s.events().contains("broke yesterday's high"), s.events().toString());
    }

    @Test void quietMarketWakesNothing() {
        var s = ScalpIndicators.build("NIFTY", series(false), daily(), at(10 * 60 + 40), Double.NaN);
        assertNotNull(s);
        assertFalse(s.events().contains("strong green candle"));
    }

    @Test void incompleteCandleIsIgnored() {
        // at 10:30:30 the 10:30 candle is still forming: the strong candle must not count yet
        var s = ScalpIndicators.build("NIFTY", series(true), daily(), at(10 * 60 + 30).plusSeconds(30), Double.NaN);
        assertNotNull(s);
        assertFalse(s.events().contains("strong green candle"));
    }

    @Test void demaFollowsPriceCloserThanEma() {
        var up = new ArrayList<Double>();
        for (int i = 0; i < 60; i++) up.add(100.0 + i);
        double dema = ScalpIndicators.dema(up, 9);
        double ema = ScalpIndicators.emaSeries(up, 9).get(59);
        assertTrue(Math.abs(159 - dema) < Math.abs(159 - ema));
    }

    @Test void newContextFieldsArePresent() {
        var s = ScalpIndicators.build("NIFTY", series(false), daily(), at(10 * 60 + 40), Double.NaN);
        assertNotNull(s);
        for (String k : List.of("regime", "emaCrossesLast20m", "range20mInRanges", "greenCandlesInARow", "runLast10mInRanges", "failedBreakoutAbove"))
            assertTrue(s.data().containsKey(k), k);
        assertTrue(List.of("SIDEWAYS", "TREND_UP", "TREND_DOWN", "MIXED", "BREAKOUT_TRANSITION", "HIGH_VOLATILITY", "LOW_VOLATILITY").contains(s.data().get("regime")), String.valueOf(s.data().get("regime")));
        assertNotNull(s.data().get("regimeFacts"));
    }

    @Test void aStrongGreenCandleCountsAsAStreakAndARun() {
        var s = ScalpIndicators.build("NIFTY", series(true), daily(), at(10 * 60 + 40), Double.NaN);
        assertNotNull(s);
        assertTrue((int) s.data().get("greenCandlesInARow") >= 1);
        assertTrue((double) s.data().get("runLast10mInRanges") > 1.0);
        assertEquals(false, s.data().get("failedBreakoutAbove"));
    }

    @Test void breakoutThatFallsBackIsFlagged() {
        var bars = new ArrayList<Ohlcv>();
        double p = 100;
        for (int m = Candles.OPEN_MIN; m < 15 * 60 + 25; m++) { double c = 100 + 0.2 * Math.sin(m / 3.0); bars.add(bar(YEST, m, p, Math.max(p, c) + 0.1, Math.min(p, c) - 0.1, c)); p = c; }
        int start = Candles.OPEN_MIN;
        for (int m = start; m < start + 80; m++) { double c = 100.3 + 0.1 * Math.sin(m / 3.0); bars.add(bar(TODAY, m, p, Math.max(p, c) + 0.1, Math.min(p, c) - 0.1, c)); p = c; }
        // poke well above the earlier highs for one candle, then close back inside
        bars.add(bar(TODAY, start + 80, p, p + 3, p - 0.05, p + 2.5));
        for (int m = start + 81; m < start + 86; m++) { bars.add(bar(TODAY, m, p, p + 0.1, p - 0.1, 100.2)); p = 100.2; }
        var s = ScalpIndicators.build("NIFTY", bars, daily(), at(start + 86), Double.NaN);
        assertNotNull(s);
        assertEquals(true, s.data().get("failedBreakoutAbove"));
    }
}
