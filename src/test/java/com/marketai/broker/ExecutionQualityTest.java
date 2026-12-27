package com.marketai.broker;

import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Real order quality: it measures, and holds back new orders only after clearly bad fills. */
class ExecutionQualityTest {
    static ExecutionLedger.Order order(String tag, String side, String status, int filled, double avg) { return new ExecutionLedger.Order(tag, "c", "NSE_FO|1", side, 75, "b", status, filled, avg, "2026-12-28", "LIMIT"); }

    @Test void slippageIsCountedAgainstTheTrader() {
        var q = new ExecutionQualityMonitor(null); // no journal: measuring must still work
        q.sent("a", "BUY", "NSE_FO|1", "LIMIT", 75, 100, 101, 1000); q.answered("a", true, 1250);
        q.sent("b", "SELL", "NSE_FO|1", "SL", 75, 90, 89, 2000);
        q.update(List.of(order("a", "BUY", "complete", 75, 101), order("b", "SELL", "open", 0, 0)), 3000);
        @SuppressWarnings("unchecked") var buy = (Map<String, Object>) q.status().get("buy"); @SuppressWarnings("unchecked") var sell = (Map<String, Object>) q.status().get("sell");
        assertEquals(1.0, (double) buy.get("avgSlipPct"), 1e-9); assertEquals(250L, buy.get("avgAnswerMs"));
        assertNull(sell.get("avgSlipPct"), "nothing sold yet");
        q.update(List.of(order("b", "SELL", "complete", 75, 88.2)), 4000);
        @SuppressWarnings("unchecked") var after = (Map<String, Object>) q.status().get("sell");
        assertEquals(2.0, (double) after.get("avgSlipPct"), 1e-9, "sold lower than planned is a loss too");
    }

    @Test void badFillsOrRefusalsHoldBackNewOrders() {
        var l = new ArrayList<ExecutionQualityMonitor.Fill>();
        for (int i = 0; i < 5; i++) { var f = new ExecutionQualityMonitor.Fill(); f.side = "BUY"; f.filled = 75; f.expected = 100; f.paid = 102; f.day = "d"; f.status = "complete"; l.add(f); }
        assertNull(ExecutionQualityMonitor.blocker(l.subList(0, 4), "d"), "too few to judge");
        assertNotNull(ExecutionQualityMonitor.blocker(l, "d"));
        for (var f : l) f.paid = 100.2; assertNull(ExecutionQualityMonitor.blocker(l, "d"));
        for (int i = 0; i < 3; i++) { l.get(i).status = "rejected"; } assertNotNull(ExecutionQualityMonitor.blocker(l, "d")); assertNull(ExecutionQualityMonitor.blocker(l, "next day"));
    }

    @Test void matchingWithTheBrokerRefusesImpossibleFills() {
        assertTrue(ExecutionChecks.validFill(0, 75, 25, 100, "open")); assertTrue(ExecutionChecks.validFill(25, 75, 75, 100, "complete"));
        assertFalse(ExecutionChecks.validFill(50, 75, 25, 100, "open"), "fills never shrink"); assertFalse(ExecutionChecks.validFill(0, 75, 100, 100, "open"), "more than ordered");
        assertFalse(ExecutionChecks.validFill(0, 75, 25, 100, "complete"), "complete means all of it"); assertFalse(ExecutionChecks.validFill(0, 75, 25, 0, "open"), "a fill has a price");
        assertFalse(ExecutionChecks.validFill(0, 75, 75, 100, "rejected"));
    }

    @Test void theRiskLimitsRefuseWhatTheyShould() {
        var r = new RiskLimits(20000, 250, 2000, 5);
        assertNull(r.why(100, 100, 75, 50000, 0, 0.97)); // 75 x 3 = 225 at risk
        assertNotNull(r.why(100, 100, 75, 50000, 0, 0.95), "375 at risk is above 250");
        assertNotNull(r.why(100, 100, 75, 50000, -1900, 0.97), "only 100 left before the daily stop");
        assertNotNull(r.why(101, 100, 75, 50000, 0, 0.97), "the price ran away"); assertNotNull(r.why(100, 100, 75, 5000, 0, 0.97), "not enough money");
        assertNotNull(r.why(Double.NaN, 100, 75, 50000, 0, 0.97)); assertNotNull(r.why(100, 100, 75, 50000, 0, 1.0));
    }
}
