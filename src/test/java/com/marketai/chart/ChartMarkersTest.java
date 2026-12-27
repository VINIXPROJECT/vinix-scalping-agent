package com.marketai.chart;

import com.marketai.strategy.ShadowTracker;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ChartMarkersTest {
    static ShadowTracker.Shadow open() {
        var s = new ShadowTracker.Shadow();
        s.id = UUID.randomUUID(); s.strategy = "AI scalp"; s.symbol = "NIFTY 26000 CE"; s.direction = "CE"; s.status = "OPEN";
        s.created = Instant.parse("2026-12-24T04:30:00Z"); s.timeStop = s.created.plusSeconds(900);
        s.underlyingEntry = 26010.126; s.underlyingStop = 25990; s.underlyingTarget = 26050;
        return s;
    }

    @Test void openTradeHasNoExit() {
        var m = ChartData.markers(List.of(open())).get(0);
        assertEquals("AI scalp", m.rule());
        assertEquals("OPEN", m.status());
        assertNull(m.closedAt());
        assertNull(m.exit());
        assertNull(m.r());
        assertEquals(26010.13, m.entry());
        assertEquals(m.openedAt() + 900, m.timeStopAt());
    }

    @Test void closedTradeCarriesExitAndResult() {
        var s = open();
        s.status = "CLOSED"; s.outcome = "Target hit"; s.closed = s.created.plusSeconds(480); s.exitUnderlying = 26050; s.r = 1.9; s.pnlKnown = true; s.pnlInr = 812.4;
        var m = ChartData.markers(List.of(s)).get(0);
        assertEquals(26050.0, m.exit());
        assertEquals(1.9, m.r());
        assertEquals(812.0, m.rupees());
        assertEquals(m.openedAt() + 480, m.closedAt());
        assertEquals("Target hit", m.outcome());
    }

    @Test void tradesWithoutAStartTimeAreSkipped() {
        var s = open(); s.created = null;
        assertTrue(ChartData.markers(List.of(s)).isEmpty());
    }
}
