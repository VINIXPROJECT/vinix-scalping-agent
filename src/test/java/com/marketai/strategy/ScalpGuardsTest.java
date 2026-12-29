package com.marketai.strategy;

import com.marketai.ai.ScalpAi;
import com.marketai.audit.Ohlcv;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Fixed entry checks, waiting setups, the market regime, pretend trades after a skip and the day's AI budget. */
class ScalpGuardsTest {
    static ScalpIndicators.Snap snap(Map<String, Object> more, String... events) {
        var d = new LinkedHashMap<String, Object>(Map.of("regime", "TREND_UP", "trend5m", "UP", "priceVsVwapInRanges", 1.0, "priceVsEma21InRanges", 0.8));
        d.putAll(more);
        return new ScalpIndicators.Snap(d, 25000, 10, 25, List.of(events));
    }
    static ScalpAi.Decision call(double conf, String setup) { return new ScalpAi.Decision(true, conf, "c1", 24985, 25022, 15, "x", false, null, setup); }
    static ScalpAi.Decision put(double conf, String setup) { return new ScalpAi.Decision(true, conf, "c4", 25015, 24978, 15, "x", true, null, setup); }
    static String code(String s) { return s == null ? null : s.substring(0, s.indexOf(':')); }

    @Test void aCleanTradePasses() {
        assertNull(ScalpEntryValidator.check(call(0.6, null), snap(Map.of()), 1.5));
        assertEquals("PREMIUM_UNKNOWN", code(ScalpEntryValidator.check(call(0.9, null), snap(Map.of()), null)), "not known is not confirmed");
        assertNull(ScalpEntryValidator.check(put(0.6, null), snap(Map.of("regime", "TREND_DOWN", "trend5m", "DOWN", "priceVsVwapInRanges", -1.0, "priceVsEma21InRanges", -0.8)), 1.0));
    }

    @Test void plainContradictionsAreRefused() {
        assertEquals("SIDEWAYS", code(ScalpEntryValidator.check(call(0.8, null), snap(Map.of("regime", "SIDEWAYS")), 1.0)));
        assertNull(ScalpEntryValidator.check(call(0.8, null), snap(Map.of("regime", "SIDEWAYS"), "broke the 10-minute high"), 1.0), "a real break is allowed");
        assertEquals("SIDEWAYS", code(ScalpEntryValidator.check(put(0.8, null), snap(Map.of("regime", "SIDEWAYS"), "broke the 10-minute high"), 1.0)), "but not against the break");
        assertEquals("FAILED_BREAKOUT", code(ScalpEntryValidator.check(call(0.8, null), snap(Map.of("failedBreakoutAbove", true)), 1.0)));
        assertEquals("AGAINST_TREND", code(ScalpEntryValidator.check(call(0.8, null), snap(Map.of("trend5m", "DOWN", "priceVsVwapInRanges", -1.0)), 1.0)));
        assertEquals("EXTENDED", code(ScalpEntryValidator.check(call(0.8, null), snap(Map.of("priceVsEma21InRanges", 4.0)), 1.0)));
        assertEquals("PREMIUM_NOT_CONFIRMING", code(ScalpEntryValidator.check(call(0.8, null), snap(Map.of()), -3.0)));
        assertEquals("LOW_ROOM", code(ScalpEntryValidator.check(call(0.8, null), snap(Map.of("prevHigh", 25006.0)), 1.0)));
    }

    @Test void theLowABreakHasJustMadeIsNotASupport() {
        var base = Map.<String, Object>of("regime", "TREND_DOWN", "trend5m", "DOWN", "priceVsVwapInRanges", -1.0, "priceVsEma21InRanges", -0.8, "dayLow", 24994.0, "recentLow20m", 25003.0);
        var now = new LinkedHashMap<>(base); now.put("localFacts", Map.of("dayLowBefore", 25003.0)); var p = put(0.6, null);
        assertNull(ScalpEntryValidator.check(p, snap(now), 1.0), "the low of the breaking candle itself"); assertTrue(ScalpEntryValidator.paperOnly(p, snap(now)), "but a real order keeps the stricter reading");
        now.put("localFacts", Map.of("dayLowBefore", 24994.0)); assertEquals("LOW_ROOM", code(ScalpEntryValidator.check(p, snap(now), 1.0)), "a low that was there before still counts"); assertEquals("LOW_ROOM", code(ScalpEntryValidator.check(p, snap(base), 1.0)), "without the earlier reading: as before");
        var up = new LinkedHashMap<String, Object>(Map.of("dayHigh", 25006.0, "recentHigh20m", 24997.0, "localFacts", Map.of("dayHighBefore", 24997.0))); assertNull(ScalpEntryValidator.check(call(0.6, null), snap(up), 1.0)); assertTrue(ScalpEntryValidator.paperOnly(call(0.6, null), snap(up)));
        up.put("prevHigh", 25006.0); assertEquals("LOW_ROOM", code(ScalpEntryValidator.check(call(0.6, null), snap(up), 1.0)), "yesterday's high is a real level"); assertFalse(ScalpEntryValidator.paperOnly(call(0.6, null), snap(Map.of())));
    }

    @Test void aWildMarketIsJudgedOnFactsNotOnConfidence() {
        var wild = Map.<String, Object>of("regime", "HIGH_VOLATILITY");
        assertEquals("HIGH_VOLATILITY", code(ScalpEntryValidator.check(call(0.95, null), snap(wild), 3.0)), "sure, but nothing broke");
        assertEquals("HIGH_VOLATILITY", code(ScalpEntryValidator.check(call(0.95, null), snap(wild, "broke the 10-minute high"), -0.5)), "option not rising");
        assertEquals("HIGH_VOLATILITY", code(ScalpEntryValidator.check(call(0.95, null), snap(Map.of("regime", "HIGH_VOLATILITY", "trend5m", "MIXED"), "broke the 10-minute high"), 3.0)));
        assertNull(ScalpEntryValidator.check(call(0.6, null), snap(wild, "broke the 10-minute high"), 3.0));
    }

    @Test void reversalsMayGoAgainstTheTrend() {
        assertNull(ScalpEntryValidator.check(call(0.65, "RECLAIM"), snap(Map.of("trend5m", "DOWN", "priceVsVwapInRanges", -1.0, "failedBreakdownBelow", true)), 1.0));
        assertNull(ScalpEntryValidator.check(put(0.65, "REJECTION"), snap(Map.of("failedBreakoutAbove", true)), 1.0));
    }

    @Test void aWaitingSetupTriggersOnceAndRunsOut() {
        var p = new PendingSetups(); var t0 = Instant.parse("2026-12-28T05:00:00Z");
        assertNull(PendingSetups.invalid(false, 25020, 25000, 10));
        assertNotNull(PendingSetups.invalid(false, 24990, 25000, 10), "a call waits for a rise");
        assertNotNull(PendingSetups.invalid(true, 24900, 25000, 10), "too far away");
        p.add("N", "NIFTY", false, 25020, 10, t0, "break");
        p.price("N", 25019, t0.plusSeconds(30)); assertNull(p.take("N", t0.plusSeconds(31)));
        p.price("N", 25021, t0.plusSeconds(60)); p.price("N", 25000, t0.plusSeconds(63)); // touched and fell back: still worth a look
        assertEquals(PendingSetups.Status.TRIGGERED, p.take("N", t0.plusSeconds(65)).status());
        assertNull(p.take("N", t0.plusSeconds(66)));
        p.add("N", "NIFTY", true, 24980, 5, t0, "x");
        p.price("N", 24970, t0.plusSeconds(400));
        assertEquals(PendingSetups.Status.EXPIRED, p.take("N", t0.plusSeconds(400)).status(), "reached too late");
    }

    @Test void theAiCanAnswerWait() throws Exception {
        var m = new com.fasterxml.jackson.databind.ObjectMapper();
        var parse = ScalpAi.class.getDeclaredMethod("parse", com.fasterxml.jackson.databind.JsonNode.class); parse.setAccessible(true);
        var d = (ScalpAi.Decision) parse.invoke(null, m.readTree("{\"decision\":\"WAIT_PUT\",\"confidence\":0.6,\"waitLevel\":24980,\"waitMinutes\":8,\"reason\":\"break\"}"));
        assertFalse(d.take()); assertTrue(d.waiting()); assertTrue(d.put()); assertEquals(24980, d.trigger(), 1e-9); assertEquals(8, d.waitMinutes());
        var r = (ScalpAi.Decision) parse.invoke(null, m.readTree("{\"decision\":\"BUY_PUT\",\"confidence\":0.7,\"stop\":101,\"target\":98,\"timeStopMinutes\":10,\"setup\":\"REJECTION\"}"));
        assertEquals("REJECTION", r.setup()); assertFalse(r.waiting());
        var c = (ScalpAi.Decision) parse.invoke(null, m.readTree("{\"decision\":\"BUY_CALL\",\"confidence\":0.7,\"stop\":99,\"target\":102,\"timeStopMinutes\":10,\"setup\":\"REJECTION\"}"));
        assertNull(c.setup(), "a rejection is a put setup");
    }

    @Test void theAiBudgetLastsAllDay() {
        assertEquals(27, ScalpAi.allowance(60, 11 * 60, 885, true));
        assertTrue(ScalpAi.allowance(60, 10 * 60, 885, false) <= 10, "ordinary candles keep to an even pace");
        assertEquals(45, ScalpAi.allowance(60, 13 * 60, 885, true));
        assertEquals(60, ScalpAi.allowance(60, 14 * 60, 885, true));
        assertEquals(60, ScalpAi.allowance(60, 885, 885, false));
    }

    static SkipTracker.Look look(String lean) {
        var l = new SkipTracker.Look();
        l.at = Instant.parse("2026-12-28T05:00:00Z"); l.symbol = "NIFTY"; l.spot = 25000; l.atr1 = 10; l.decision = "SKIP"; l.code = "OTHER";
        SkipTracker.simulate(l, lean, lean == null ? null : "NSE_FO|1", 100, 75);
        return l;
    }

    @Test void aSkipIsJudgedByThePretendTradeAfterCharges() {
        var good = look("CE"); assertFalse(SkipTracker.step(good, 24990, 95, good.at.plusSeconds(20)));
        assertTrue(SkipTracker.step(good, 24985, 90, good.at.plusSeconds(40))); assertEquals("CORRECT", good.verdict); assertTrue(good.simNetInr < 0);
        var missed = look("PE"); assertTrue(SkipTracker.step(missed, 24977, 112, missed.at.plusSeconds(50))); assertEquals("MISSED", missed.verdict);
        var charges = look("CE"); assertTrue(SkipTracker.step(charges, 25023, 100.3, charges.at.plusSeconds(50))); assertEquals("CORRECT", charges.verdict, "right about the index, but charges ate it");
        var time = look("CE");
        for (int i = 1; i < 60; i++) assertFalse(SkipTracker.step(time, 25005, 104, time.at.plusSeconds(20L * i)));
        assertTrue(SkipTracker.step(time, 25005, 104, time.at.plusSeconds(1200))); assertEquals("NEUTRAL", time.verdict);
        var blind = look("CE"); assertTrue(SkipTracker.step(blind, 0, 0, blind.at.plusSeconds(61))); assertEquals("UNVERIFIED", blind.verdict);
        assertEquals("NEUTRAL", look(null).verdict);
        assertEquals("CE", SkipTracker.leanOf(true, 0.5)); assertEquals("PE", SkipTracker.leanOf(false, -0.5)); assertNull(SkipTracker.leanOf(true, -0.5));
    }

    static List<Ohlcv> bars(int n, java.util.function.IntToDoubleFunction close, java.util.function.IntToDoubleFunction half) {
        var out = new ArrayList<Ohlcv>(); var t = Instant.parse("2026-12-28T03:45:00Z");
        double prev = close.applyAsDouble(0);
        for (int i = 0; i < n; i++) { double c = close.applyAsDouble(i), h = half.applyAsDouble(i); out.add(new Ohlcv(t.plusSeconds(60L * i), prev, Math.max(prev, c) + h, Math.min(prev, c) - h, c, 0, 0)); prev = c; }
        return out;
    }

    @Test void regimesAreTold() {
        var up = MarketRegime.classify(bars(120, i -> 25000 + i * 3, i -> 3), 25340, 25310, 9, 0, 9, true, "UP");
        assertEquals("TREND_UP", up.name()); assertTrue(up.efficiency() > 0.95);
        assertEquals("SIDEWAYS", MarketRegime.classify(bars(120, i -> 25000 + (i % 2) * 4, i -> 3), 25002, 25002, 10, 9, 2.5, true, "MIXED").name());
        assertEquals("HIGH_VOLATILITY", MarketRegime.classify(bars(120, i -> 25000 + (i % 2) * 4, i -> i > 113 ? 40 : 3), 25002, 25002, 10, 2, 9, true, "UP").name());
        assertEquals("TREND_DOWN", MarketRegime.classify(bars(120, i -> 25000 - i * 3, i -> 3), 24660, 24690, 9, 0, 9, false, "DOWN").name());
    }

    @Test void trueRangeCountsGaps() {
        var t = Instant.parse("2026-12-28T03:45:00Z");
        var b = List.of(new Ohlcv(t, 100, 101, 99, 100, 0, 0), new Ohlcv(t.plusSeconds(60), 110, 111, 109, 110, 0, 0));
        assertEquals(2, com.marketai.audit.Candles.averageRange(b, 2), 1e-9);
        assertEquals(11, com.marketai.audit.Candles.atr(b, 2), 1e-9);
    }
}
