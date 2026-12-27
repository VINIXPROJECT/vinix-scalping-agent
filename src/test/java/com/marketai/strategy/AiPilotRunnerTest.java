package com.marketai.strategy;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AiPilotRunnerTest {
    @Test
    void firstFailedTryWaitsOnceThenThePlainReportGoesOut() {
        assertTrue(AiPilotRunner.retryReportLater(0, true, true));
        assertFalse(AiPilotRunner.retryReportLater(1, true, true));
        assertFalse(AiPilotRunner.retryReportLater(2, true, true));
    }

    @Test
    void noWaitingWithoutAnErrorOrAfterEight() {
        assertFalse(AiPilotRunner.retryReportLater(0, false, true));
        assertFalse(AiPilotRunner.retryReportLater(0, true, false));
    }

    @Test
    void reportWindowIsFrom1535To2100() {
        assertFalse(AiPilotRunner.reportWindow(15 * 60 + 34));
        assertTrue(AiPilotRunner.reportWindow(15 * 60 + 35));
        assertTrue(AiPilotRunner.reportWindow(21 * 60));
        assertFalse(AiPilotRunner.reportWindow(21 * 60 + 1));
    }

    static ShadowTracker.Shadow trade(int h, int m, String sym, String rule, String outcome, double r, double inr) {
        var s = new ShadowTracker.Shadow();
        var d = java.time.LocalDate.of(2026, 12, 23);
        s.created = d.atTime(h, m).atZone(com.marketai.audit.Candles.IST).toInstant();
        s.closed = s.created.plusSeconds(600);
        s.symbol = sym; s.strategy = rule; s.outcome = outcome; s.r = r; s.pnlInr = inr; s.pnlKnown = true;
        s.entry = 100; s.exitPremium = 112.5; s.status = "CLOSED";
        return s;
    }

    @Test
    void tradeLinesListEachTradeAndTotalByRule() {
        var out = AiPilotRunner.tradeLines(java.util.List.of(
                trade(10, 30, "NIFTY 26000 CE", "AI scalp", "Target hit", 1.2, 640),
                trade(9, 40, "TCS 4000 CE", "Scalp", "Stop hit", -1.0, -500),
                trade(11, 0, "NIFTY 26100 CE", "AI scalp", "Stop hit", -1.0, -450)));
        var lines = out.split("\n");
        assertTrue(lines[0].startsWith("1. 09:40-09:50 TCS 4000 CE [Scalp] Stop hit -1.00R INR -500"), lines[0]);
        assertTrue(lines[1].contains("10:30-10:40 NIFTY 26000 CE [AI scalp] Target hit +1.20R INR +640 (in 100.00, out 112.50)"), lines[1]);
        assertTrue(out.contains("AI scalp 2 trades +0.20R INR +190"), out);
        assertTrue(out.contains("Scalp 1 trades -1.00R INR -500"), out);
    }

    @Test
    void noTradesGivesNoLines() {
        assertEquals("", AiPilotRunner.tradeLines(java.util.List.of()));
    }
}
