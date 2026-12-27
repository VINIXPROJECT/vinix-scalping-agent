package com.marketai.strategy;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ScoreboardMetricsTest {
    private static ShadowTracker.Shadow trade(int minute, double r, double pnl, String outcome) {
        var s = new ShadowTracker.Shadow();
        s.created = Instant.parse("2026-12-24T04:00:00Z").plusSeconds(minute * 60L);
        s.closed = s.created.plusSeconds(600);
        s.r = r; s.pnlInr = pnl; s.pnlKnown = true; s.outcome = outcome; s.status = "CLOSED";
        return s;
    }

    @Test void profitFactorDrawdownAndStreaksAreWorkedOut() {
        var list = List.of(trade(0, 1.5, 300, "Target"), trade(20, -1, -200, "Stop"), trade(40, -1, -100, "Stop"), trade(60, 1.0, 100, "Target"));
        var m = ShadowTracker.metrics(list);
        assertEquals(400.0 / 300.0, (double) m.get("profitFactor"), 1e-9);
        assertEquals(300.0, (double) m.get("maxDrawdownInr"), 1e-9);
        assertEquals(2, m.get("worstLosingStreak"));
        assertEquals(200.0, (double) m.get("avgWinInr"), 1e-9);
        assertEquals(-150.0, (double) m.get("avgLossInr"), 1e-9);
        assertEquals(10.0, (double) m.get("avgHoldMinutes"), 1e-9);
        assertEquals(50.0, (double) m.get("targetHitPct"), 1e-9);
    }

    @Test void whatCannotBeWorkedOutIsLeftOutNotZero() {
        var onlyWins = ShadowTracker.metrics(List.of(trade(0, 1, 100, "Target")));
        assertNull(onlyWins.get("profitFactor"));
        assertNull(onlyWins.get("avgLossInr"));
        assertNull(ShadowTracker.metrics(List.of()).get("expectancyR"));
    }

    @Test void anOldOrMissingQuoteIsStale() {
        var now = Instant.parse("2026-12-24T05:00:00Z");
        assertTrue(ShadowTracker.isStale(null, now));
        var old = new com.marketai.domain.MarketTick("k", java.math.BigDecimal.ONE, java.math.BigDecimal.ONE, java.math.BigDecimal.ONE, 1, 1, 1, 1, null, null, now, now.minusSeconds(120));
        var fresh = new com.marketai.domain.MarketTick("k", java.math.BigDecimal.ONE, java.math.BigDecimal.ONE, java.math.BigDecimal.ONE, 1, 1, 1, 1, null, null, now, now.minusSeconds(3));
        assertTrue(ShadowTracker.isStale(old, now));
        assertFalse(ShadowTracker.isStale(fresh, now));
    }
}
