package com.marketai.crew;

import com.marketai.strategy.ShadowTracker;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class LessonsTest {
    static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");

    static ShadowTracker.Shadow trade(String sym, String dir, String istTimeUtc, double r, int daysAgo) {
        var s = new ShadowTracker.Shadow();
        s.id = UUID.randomUUID();
        s.underlyingSymbol = sym; s.direction = dir; s.r = r; s.status = "CLOSED"; s.outcome = r > 0 ? "Target" : "Stop";
        s.created = Instant.parse("2026-12-" + String.format("%02d", 22 - daysAgo) + "T" + istTimeUtc + "Z");
        s.closed = s.created.plusSeconds(600);
        s.entry = 100; s.premiumStop = 80; s.quantity = 75; s.pnlKnown = true; s.pnlInr = r * 1500; // a checked option result of the same size
        return s;
    }

    @Test void sessionIsSplitIntoThreeWindows() {
        assertEquals("09-11", Lessons.window(Instant.parse("2026-12-22T04:00:00Z"))); // 09:30 IST
        assertEquals("11-13", Lessons.window(Instant.parse("2026-12-22T06:30:00Z"))); // 12:00 IST
        assertEquals("13-15", Lessons.window(Instant.parse("2026-12-22T08:30:00Z"))); // 14:00 IST
    }

    @Test void aGroupBecomesAFilterOnlyWithEnoughTradesAndAClearlyNegativeAverage() {
        var list = new ArrayList<ShadowTracker.Shadow>();
        for (int i = 0; i < 8; i++) list.add(trade("NIFTY", "CE", "04:00:00", -0.5, i % 5)); // 8 losers in the 09-11 window
        for (int i = 0; i < 7; i++) list.add(trade("BANKNIFTY", "CE", "04:00:00", -1.0, i % 5)); // only 7: not enough
        for (int i = 0; i < 8; i++) list.add(trade("SENSEX", "CE", "04:00:00", i % 2 == 0 ? 1.0 : -1.0, i % 5)); // average zero
        var f = Lessons.computeFilters(list, NOW);
        assertEquals(1, f.size());
        assertEquals("NIFTY", f.get(0).underlying());
        assertEquals("09-11", f.get(0).window());
        assertEquals(8, f.get(0).trades());
    }

    @Test void oldTradesNoLongerCountSoAFilterFadesOut() {
        var list = new ArrayList<ShadowTracker.Shadow>();
        for (int i = 0; i < 8; i++) list.add(trade("NIFTY", "CE", "04:00:00", -0.5, 5));
        assertEquals(1, Lessons.computeFilters(list, NOW).size());
        assertTrue(Lessons.computeFilters(list, NOW.plusSeconds(61L * 86400)).isEmpty(), "older than 60 days: ignored");
    }

    @Test void recentWinsPullTheAverageUpAndLiftTheFilter() {
        var list = new ArrayList<ShadowTracker.Shadow>();
        for (int i = 0; i < 8; i++) list.add(trade("NIFTY", "CE", "04:00:00", -0.5, 5));
        for (int i = 0; i < 6; i++) list.add(trade("NIFTY", "CE", "04:00:00", 1.0, 1));
        assertTrue(Lessons.computeFilters(list, NOW).isEmpty(), "average is now above -0.3R");
    }

    @Test void directionsAreSeparate() {
        var list = new ArrayList<ShadowTracker.Shadow>();
        for (int i = 0; i < 8; i++) list.add(trade("NIFTY", "PE", "04:00:00", -0.5, 3));
        var f = Lessons.computeFilters(list, NOW);
        assertEquals("PE", f.get(0).direction());
    }

    @Test void theBoardKeepsOnlyTheNewestTracesAndKnownAgents() {
        var b = new CrewBoard();
        for (int i = 0; i < 40; i++) b.add(new CrewBoard.Trace("t" + i, Instant.now(), "NIFTY", "c", "Suggested", List.of()));
        assertEquals(CrewBoard.MAX_TRACES, b.traces().size());
        assertEquals("t39", b.traces().get(0).id(), "newest first");
        b.beat("Scout", "ok");
        b.beat("Nobody", "ignored");
        assertNotNull(b.beatOf("Scout"));
        assertNull(b.beatOf("Nobody"));
        assertEquals(7, CrewBoard.AGENTS.size());
    }

    @Test void moneyCountsNotTheIndexMove() {
        var list = new ArrayList<ShadowTracker.Shadow>();
        for (int i = 0; i < 8; i++) { var s = trade("NIFTY", "CE", "04:00:00", 1.0, i % 5); s.pnlInr = -900; list.add(s); } // right about the index, lost on the option
        assertEquals(1, Lessons.computeFilters(list, NOW).size());
        list.forEach(s -> s.pnlKnown = false);
        assertTrue(Lessons.computeFilters(list, NOW).isEmpty(), "without a checked price an index win says nothing");
    }
}
