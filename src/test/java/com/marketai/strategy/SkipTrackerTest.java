package com.marketai.strategy;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SkipTrackerTest {
    static SkipTracker.Look look(String decision, String code, double atr1, Double move20) {
        var l = new SkipTracker.Look();
        l.at = Instant.parse("2026-12-24T09:40:00Z");
        l.symbol = "NIFTY"; l.underlyingKey = "NSE_INDEX|Nifty 50";
        l.decision = decision; l.code = code; l.atr1 = atr1; l.spot = 25000; l.move20 = move20;
        return l;
    }

    @Test void directionNeedsAMoveOfOneAndAHalfRanges() {
        assertEquals("UP", SkipTracker.direction(look("SKIP", "X", 10, 15.0)));
        assertEquals("DOWN", SkipTracker.direction(look("SKIP", "X", 10, -15.0)));
        assertEquals("FLAT", SkipTracker.direction(look("SKIP", "X", 10, 14.9)));
        assertNull(SkipTracker.direction(look("SKIP", "X", 10, null)), "not measured yet");
        assertNull(SkipTracker.direction(look("SKIP", "X", 0, 5.0)), "no range, no verdict");
    }

    @Test @SuppressWarnings("unchecked") void summaryCountsSkipsByCodeAndWhatHappenedNext() {
        var t = new SkipTracker(null, null);
        t.record(look("SKIP", "SIDEWAYS", 10, 2.0));      // flat: the skip saved a loss
        t.record(look("SKIP", "SIDEWAYS", 10, -20.0));    // index fell: a put was missed
        t.record(look("SKIP", "LATE", 10, 30.0));         // index rose: a call was missed
        t.record(look("SKIP", "LATE", 10, null));         // not measured
        t.record(look("CALL", null, 10, 40.0));           // a taken trade is not counted as a skip
        var s = t.summary();
        assertEquals(5, s.get("looks"));
        assertEquals(4, s.get("skips"));
        assertEquals(3, s.get("skipsMeasured"));
        assertEquals(1, s.get("skipsIndexUp"));
        assertEquals(1, s.get("skipsIndexDown"));
        assertEquals(1, s.get("skipsFlat"));
        var codes = (List<Map<String, Object>>) s.get("byCode");
        var side = codes.stream().filter(c -> "SIDEWAYS".equals(c.get("code"))).findFirst().orElseThrow();
        assertEquals(2, side.get("count"));
        assertEquals(1, side.get("flat"));
        assertEquals(1, side.get("indexDown"));
        assertEquals(-0.9, (double) side.get("avgMove20InAtr"), 1e-9);
        assertEquals(5, ((List<?>) s.get("recent")).size());
    }

    @Test void looksAreCappedAtSixHundred() {
        var t = new SkipTracker(null, null);
        for (int i = 0; i < 650; i++) t.record(look("SKIP", "OTHER", 10, null));
        assertEquals(600, t.summary().get("looks"));
    }
}
