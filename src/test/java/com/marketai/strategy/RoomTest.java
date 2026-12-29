package com.marketai.strategy;

import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class RoomTest {
    static final Instant T = Instant.parse("2026-12-29T08:15:20Z");
    static Room put() { return Room.of(true, 82000, 82100, 81950, "today's low", 50, 1.3, 1.8); }
    static SkipTracker.Look look(Room r, Instant at, String symbol) {
        var l = new SkipTracker.Look(); l.at = at; l.symbol = symbol; l.decision = "SKIP"; l.code = "LOW_ROOM"; l.reason = "x"; l.spot = r.entry(); l.atr1 = 40; l.room = r;
        SkipTracker.simulateSetup(l, r.put(), "BSE_FO|1", 100, 0.5, 20, r.stop(), r.entry() - r.reward(), 12, ScalpFamily.PULLBACK, "local-v3", Map.of()); return l;
    }
    @Test void theMessageHasTheRealNumbers() {
        assertEquals("""
                Reason: not enough room to the target
                Entry: 82000.00
                Stop-loss: 82100.00
                Nearest support: 81950.00 (today's low)
                Possible gain: 50.0 points (ends just before that level)
                Risk: 100.0 points
                Actual R:R: 0.50
                Required R:R: 1.30""", put().lines());
        assertEquals("not enough room: 50 points to gain against 100 at risk (0.50, needs 1.30)", put().line()); assertEquals(81820, put().fullTarget(), 1e-9);
        assertTrue(Room.of(false, 100, 90, 113, "yesterday's high", 12.97, 1.3, 1.8).lines().contains("Actual R:R: 1.29"), "cut off, so it never looks like enough");
        assertNull(Room.of(true, 82000, 82000, 81950, "x", 50, 1.3, 1.8)); assertNull(Room.of(true, 82000, 82100, Double.NEGATIVE_INFINITY, "x", 50, 1.3, 1.8)); assertNull(Room.of(false, 100, 90, 105, "x", 5, 1.3, Double.POSITIVE_INFINITY).fullTarget());
    }
    @Test void theSkippedTradeIsFollowedPastTheLevel() {
        var a = look(put(), T, "SENSEX"); assertFalse(SkipTracker.full(a, 81940, 120, T.plusSeconds(30)), "at the level is not yet the normal target"); assertTrue(SkipTracker.full(a, 81815, 160, T.plusSeconds(60))); assertEquals("Target", a.fullOutcome); assertTrue(a.fullNetInr > 0);
        var b = look(put(), T, "SENSEX"); assertTrue(SkipTracker.full(b, 82100, 60, T.plusSeconds(30))); assertEquals("Stop", b.fullOutcome); assertTrue(b.fullNetInr < 0); assertFalse(SkipTracker.full(b, 81000, 200, T.plusSeconds(40)), "decided once");
        var c = look(put(), T, "SENSEX"); for (int s = 30; s < 720; s += 30) assertFalse(SkipTracker.full(c, 82010, 99, T.plusSeconds(s))); assertTrue(SkipTracker.full(c, 82010, 99, T.plusSeconds(720))); assertEquals("Time", c.fullOutcome);
        var d = look(put(), T, "SENSEX"); assertTrue(SkipTracker.full(d, 81000, 200, T.plusSeconds(200))); assertEquals("No prices", d.fullOutcome, "a gap could hide the stop");
    }
    @Test @SuppressWarnings("unchecked") void theStatisticsCountEachCaseOnce() {
        var t = new SkipTracker(null, null); var a = look(put(), T, "SENSEX"); a.fullOutcome = "Target"; a.fullNetInr = 500; var again = look(put(), T.plusSeconds(60), "SENSEX"); again.fullOutcome = "Target"; again.fullNetInr = 500;
        var b = look(Room.of(true, 25000, 25010, 24990, "x", 12, 1.3, 1.8), T, "NIFTY"); b.fullOutcome = "Stop"; b.fullNetInr = -300; var open = look(put(), T.plusSeconds(3000), "SENSEX"); for (var l : List.of(a, again, b, open)) t.record(l);
        var m = (Map<String, Object>) t.summary().get("room"); var all = ((List<Map<String, Object>>) m.get("rows")).get(0); assertEquals(3, all.get("cases")); assertEquals(2, all.get("finished")); assertEquals(1, all.get("target")); assertEquals(1, all.get("stop")); assertEquals(200.0, (double) all.get("netInr"), 1e-9); assertEquals(true, m.get("early"));
        var bands = (List<Map<String, Object>>) m.get("bands"); assertEquals(0, bands.get(0).get("cases")); assertEquals(2, bands.get(1).get("cases")); assertEquals(1, bands.get(2).get("cases"));
    }
    @Test void waitsNeverPushTheNumbersOut() {
        var t = new SkipTracker(null, null); t.record(look(put(), T, "SENSEX")); for (int i = 0; i < 700; i++) { var w = new SkipTracker.Look(); w.at = T.plusSeconds(i); w.symbol = "NIFTY"; w.decision = "WAIT_PUT"; t.record(w); }
        var l = t.since(LocalDate.of(2026, 12, 29)); assertEquals(601, l.size()); assertNotNull(l.get(0).room);
    }
    @Test void itSurvivesTheDatabase() throws Exception {
        var j = new com.fasterxml.jackson.databind.ObjectMapper().configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false).configure(com.fasterxml.jackson.databind.SerializationFeature.FAIL_ON_EMPTY_BEANS, false); var s = j.writeValueAsString(put()); assertEquals(put(), j.readValue(s, Room.class));
    }
}
