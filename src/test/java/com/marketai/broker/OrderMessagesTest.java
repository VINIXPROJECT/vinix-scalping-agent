package com.marketai.broker;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OrderMessagesTest {
    static ExecutionLedger.Order o(String side, int qty, String status, int filled, double avg, String kind) {
        return new ExecutionLedger.Order("t", "c", "NSE_FO|123", side, qty, "b1", status, filled, avg, "2026-12-24", kind);
    }

    @Test void unfilledBuyIsSilent() { assertNull(ExecutionLedger.describe(o("BUY", 75, "open", 0, 0, "LIMIT"), 0)); }

    @Test void fullAndPartialBuyFills() {
        assertTrue(ExecutionLedger.describe(o("BUY", 75, "complete", 75, 101.5, "LIMIT"), 0).startsWith("BUY FILLED: 75 of NSE_FO|123 at an average of 101.50"));
        assertTrue(ExecutionLedger.describe(o("BUY", 75, "open", 30, 101.5, "LIMIT"), 0).startsWith("BUY PARTLY FILLED: 30 of 75"));
    }

    @Test void protectiveStopPlaced() {
        assertTrue(ExecutionLedger.describe(o("SELL", 75, "open", 0, 0, "SL"), 100).startsWith("PROTECTIVE STOP ORDER PLACED"));
        assertNull(ExecutionLedger.describe(o("SELL", 75, "open", 0, 0, "LIMIT"), 100));
    }

    @Test void sellShowsTheResult() {
        var t = ExecutionLedger.describe(o("SELL", 75, "complete", 75, 110, "LIMIT"), 100);
        assertTrue(t.startsWith("SELL FILLED (exit): 75"), t);
        assertTrue(t.contains("Bought at 100.00, sold at 110.00: about INR +750 before brokerage and taxes"), t);
        var s = ExecutionLedger.describe(o("SELL", 75, "complete", 75, 92, "SL"), 100);
        assertTrue(s.startsWith("SELL FILLED (stop)"), s);
        assertTrue(s.contains("INR -600"), s);
    }

    @Test void rejectionIsReported() {
        assertTrue(ExecutionLedger.describe(o("SELL", 75, "rejected", 0, 0, "SL"), 0).startsWith("BROKER REJECTED the SELL order"));
    }
}
