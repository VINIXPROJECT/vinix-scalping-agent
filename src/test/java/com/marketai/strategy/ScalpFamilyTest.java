package com.marketai.strategy;

import com.marketai.ai.ScalpAi;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Which kind of scalp a trade is, what each kind asks for, and the comparison of stricter settings. */
class ScalpFamilyTest {
    static ScalpIndicators.Snap snap(boolean green, Map<String, Object> more, String... events) {
        var d = new LinkedHashMap<String, Object>(Map.of("regime", "TREND_UP", "trend5m", "UP", "ema9AboveEma21", true, "priceVsEma21InRanges", 0.8, "priceVsVwapInRanges", 1.0,
                "lastCandle", Map.of("green", green), "recentHigh20m", 25030.0, "recentLow20m", 24990.0, "dayHigh", 25060.0));
        d.putAll(more);
        return new ScalpIndicators.Snap(d, 25000, 10, 25, List.of(events));
    }
    static ScalpAi.Decision call(String family) { return new ScalpAi.Decision(true, 0.7, "c1", 24985, 25022, 15, "x", false, null, null, false, Double.NaN, 0, family); }

    @Test void theFactsDecideNotTheName() {
        assertEquals("PULLBACK", ScalpFamily.of(call("PULLBACK"), snap(true, Map.of())));
        assertEquals("PULLBACK", ScalpFamily.of(call("BREAKOUT"), snap(true, Map.of())), "nothing broke, but it is a pullback");
        assertEquals("BREAKOUT", ScalpFamily.of(call(null), snap(true, Map.of(), "broke the 10-minute high")));
        assertEquals("OTHER", ScalpFamily.of(call("BREAKOUT"), snap(false, Map.of())), "red candle, nothing broke");
        assertEquals("OTHER", ScalpFamily.of(call("PULLBACK"), snap(true, Map.of("priceVsEma21InRanges", 3.0))), "too far from its average to be a pullback");
        assertEquals("RETEST", ScalpFamily.of(call("RETEST"), snap(true, Map.of("openingRangeHigh", 24992.0))));
        assertFalse("RETEST".equals(ScalpFamily.of(call("RETEST"), snap(true, Map.of("openingRangeHigh", 24992.0, "dayHigh", 25000.0)))), "the level was never really passed");
        assertEquals("RANGE", ScalpFamily.of(call("RANGE"), snap(true, Map.of("regime", "SIDEWAYS", "trend5m", "MIXED", "distToRecentLowInRanges", 1.0))));
        assertEquals("RECLAIM", ScalpFamily.of(new ScalpAi.Decision(true, 0.7, "c1", 24985, 25022, 15, "x", false, null, "RECLAIM"), snap(true, Map.of())));
    }

    @Test void onlyThreeKindsMayEverBeReal() {
        assertTrue(ScalpFamily.live("BREAKOUT") && ScalpFamily.live("PULLBACK") && ScalpFamily.live("RETEST"));
        for (String f : new String[]{"RANGE", "RECLAIM", "REJECTION", "OTHER", null, "x"}) assertFalse(ScalpFamily.live(f));
    }

    @Test void eachKindHasItsOwnTimeAndPremiumLimit() {
        assertEquals(12, ScalpFamily.minutes("BREAKOUT", 20)); assertEquals(8, ScalpFamily.minutes("PULLBACK", 5)); assertEquals(15, ScalpFamily.minutes("RANGE", 15));
        assertTrue(ScalpEntryValidator.check(call(null), snap(true, Map.of(), "broke the 10-minute high"), 0.0).startsWith("PREMIUM_NOT_CONFIRMING"), "a breakout needs a rising option");
        assertNull(ScalpEntryValidator.check(call(null), snap(true, Map.of(), "broke the 10-minute high"), 0.5));
        assertNull(ScalpEntryValidator.check(call("PULLBACK"), snap(true, Map.of()), -1.0), "in a pullback the option may have dipped");
        var range = snap(true, Map.of("regime", "SIDEWAYS", "trend5m", "MIXED", "distToRecentLowInRanges", 1.0));
        assertNull(ScalpEntryValidator.check(call("RANGE"), range, -3.0), "a range trade is allowed in a sideways market (paper only)");
    }

    @Test void stricterSettingsAreComparedOnTheSameTrades() {
        var l = new ArrayList<ShadowTracker.Shadow>();
        for (int i = 0; i < 24; i++) { var s = PerformanceReportTest.t(i, 5, i % 2 == 0 ? 400 : -300, "x"); s.strategy = "AI scalp"; s.version = "v"; s.confidence = 0.65; s.facts = Map.of("rewardToRisk", i % 2 == 0 ? 2.0 : 1.3, "answerSeconds", 12.0); l.add(s); }
        @SuppressWarnings("unchecked") var rows = (List<Map<String, Object>>) WhatIf.build(l, "v").get("rows");
        assertEquals(24, rows.get(0).get("trades")); assertEquals(1200.0, (double) rows.get(0).get("netInr"), 1e-9);
        assertEquals(12, rows.get(1).get("trades")); assertEquals(400.0, (double) rows.get(1).get("perTradeInr"), 1e-9);
        assertTrue(((List<?>) WhatIf.build(l.subList(0, 19), "v").get("rows")).isEmpty(), "too few trades: nothing is shown");
    }

    @Test void entryFactsUseTheCurrentPrice() {
        var f = ScalpFamily.facts(call(null), snap(true, Map.of()), 25005, 1.2, 8.0);
        assertEquals(17.0 / 20, f.get("rewardToRisk"), 1e-9); assertEquals(1.0, f.get("clearPath")); assertEquals(8.0, f.get("answerSeconds"));
        assertEquals(0.0, ScalpFamily.facts(call(null), snap(true, Map.of("prevHigh", 25012.0)), 25000, null, null).get("clearPath"));
    }
}
