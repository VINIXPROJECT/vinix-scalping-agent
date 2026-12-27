package com.marketai.strategy;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class OneIndexAtATimeTest {
    private static ShadowTracker.Shadow open(String underlyingKey) {
        var s = new ShadowTracker.Shadow();
        s.underlyingKey = underlyingKey;
        s.status = "OPEN";
        return s;
    }

    @Test void anotherOpenIndexTradeBlocksANewIndexTrade() {
        var all = List.of(open("NSE_INDEX|Nifty 50"));
        assertTrue(ShadowTracker.otherIndexOpen(all, "NSE_INDEX|Nifty Bank"));
    }

    @Test void theSameIndexIsNotBlockedByItself() {
        var all = List.of(open("NSE_INDEX|Nifty 50"));
        assertFalse(ShadowTracker.otherIndexOpen(all, "NSE_INDEX|Nifty 50"));
    }

    @Test void closedTradesAndStocksDoNotBlock() {
        var closed = open("NSE_INDEX|Nifty 50");
        closed.status = "CLOSED";
        assertFalse(ShadowTracker.otherIndexOpen(List.of(closed), "NSE_INDEX|Nifty Bank"));
        assertFalse(ShadowTracker.otherIndexOpen(List.of(open("NSE_INDEX|Nifty 50")), "NSE_EQ|INE002A01018"));
    }

    @Test void riskScaleDefaultsToOne() {
        assertEquals(1.0, new ShadowTracker.Shadow().riskScale, 1e-9);
    }
}
