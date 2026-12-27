package com.marketai.strategy;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The option result of a paper trade: which prices count as proof, and what they add up to. */
class OptionResultTest {
    static ShadowTracker.Shadow t(int n, double r, double pnl, boolean stale) {
        var s = new ShadowTracker.Shadow();
        s.status = "CLOSED"; s.outcome = "Target"; s.strategy = "AI scalp"; s.direction = "CE"; s.quantity = 75; s.entry = 100; s.premiumStop = 80; s.premiumTarget = 130;
        s.created = Instant.parse("2026-12-28T04:30:00Z").plusSeconds(n * 7200L); s.closed = s.created.plusSeconds(600);
        s.r = r; s.pnlInr = pnl; s.pnlKnown = true; s.exitStale = stale;
        return s;
    }

    @Test void theOptionsOwnStopAndTargetAreReachedOnTheBid() {
        assertEquals("Premium stop", ShadowTracker.premiumHit(79.9, 80, 130));
        assertEquals("Premium target", ShadowTracker.premiumHit(130, 80, 130));
        assertNull(ShadowTracker.premiumHit(100, 80, 130));
        assertNull(ShadowTracker.premiumHit(0, 80, 130), "no bid: nothing is known");
    }

    @Test void anOldQuoteIsAnEstimateAndNeverProof() {
        var old = t(0, 1.5, 900, true);
        assertEquals("ESTIMATED", ShadowTracker.fillQuality(old));
        assertNull(ShadowTracker.netInr(old));
        var m = ShadowTracker.metrics(List.of(old, t(1, -1, -500, false)));
        assertNull(m.get("avgWinInr"), "the estimated win is left out");
        assertEquals(-500.0, (double) m.get("avgLossInr"), 1e-9);
    }

    @Test void netRIsOptionMoneyAgainstOptionRisk() {
        var s = t(0, 1.2, -300, false); // right about the index, still lost money
        assertEquals(-300.0 / (20 * 75), ShadowTracker.netR(s), 1e-9);
        s.asTradedKnown = true; s.asTradedPnlInr = 750; // the broker's own target was reached first
        assertEquals(0.5, ShadowTracker.netR(s), 1e-9);
        var noPrice = t(1, 0.7, 0, false); noPrice.pnlKnown = false;
        assertEquals(0.7, ShadowTracker.netR(noPrice), 1e-9, "without a verified price the index R is used");
    }

    @Test void confidenceIsComparedWithWhatHappened() {
        var l = new ArrayList<ShadowTracker.Shadow>();
        for (int i = 0; i < 4; i++) { var s = t(i, 1, i == 0 ? 100 : -100, false); s.confidence = 0.75; l.add(s); }
        var b = ShadowTracker.confidenceBands(l);
        assertEquals(1, b.size());
        assertEquals("70-80%", b.get(0).get("band"));
        assertEquals(75.0, (double) b.get(0).get("claimedPct"), 1e-6);
        assertEquals(25.0, (double) b.get(0).get("wonPct"), 1e-6);
    }

    static List<ShadowTracker.Shadow> record(int n, java.util.function.IntToDoubleFunction pnl) {
        var l = new ArrayList<ShadowTracker.Shadow>();
        for (int i = 0; i < n; i++) l.add(t(i * 6, 1, pnl.applyAsDouble(i), false)); // two trades a day
        return l;
    }

    @Test void anIndexWinWithoutAnOptionPriceCannotRescueARule() {
        var win = t(0, 1.5, 0, false); win.pnlKnown = false;
        assertNull(ShadowTracker.guardR(win));
        var loss = t(1, -1, 0, false); loss.pnlKnown = false;
        assertEquals(-1, ShadowTracker.guardR(loss), 1e-9);
        assertTrue(ShadowTracker.guardR(t(2, 1.2, -300, false)) < 0, "right about the index, lost money");
        var spread = t(3, 1.2, -300, false); spread.sellKey = "X"; // no single-option risk to divide by
        assertTrue(ShadowTracker.guardR(spread) < 0);
    }

    @Test void aRuleIsClearedPerIndexNotPooled() {
        var l = record(60, i -> 300);
        for (int i = 0; i < 60; i++) { l.get(i).ruleId = "r"; l.get(i).underlyingKey = i < 40 ? "NSE_INDEX|Nifty 50" : i < 50 ? "NSE_INDEX|Nifty Bank" : "NSE_EQ|A" + i; }
        assertEquals(40, StrategyApproval.ofRule(l, "r", "NSE_INDEX|Nifty 50").size());
        assertEquals(10, StrategyApproval.ofRule(l, "r", "NSE_INDEX|Nifty Bank").size());
        assertEquals(10, StrategyApproval.ofRule(l, "r", "NSE_EQ|other").size(), "stocks together, apart from the indices");
        assertEquals(0, StrategyApproval.ofRule(l, "r", "BSE_INDEX|SENSEX").size());
        assertEquals(0, StrategyApproval.ofRule(l, null, "NSE_INDEX|Nifty 50").size());
    }

    @Test void theScalperIsClearedPerIndexOnPlainCallsOnly() {
        var lim = new StrategyApproval.Limits(50, 10, 1.3, 6000, 10); String N = "NSE_INDEX|Nifty 50", B = "NSE_INDEX|Nifty Bank", X = "BSE_INDEX|SENSEX";
        var l = record(70, i -> i % 7 < 5 ? 300 : -150); // 0-4: NIFTY, 5-6: BANKNIFTY, so NIFTY wins and BANKNIFTY loses
        for (int i = 0; i < 70; i++) { var s = l.get(i); s.version = "v"; s.family = i % 2 == 0 ? "BREAKOUT" : "PULLBACK"; s.underlyingKey = i % 7 < 5 ? N : B; }
        assertTrue(StrategyApproval.scalper(l, "v", N, null, lim, 15).approved());
        var bank = StrategyApproval.scalper(l, "v", B, null, lim, 15);
        assertEquals(StrategyApproval.State.SUSPENDED, bank.state(), "the total is fine, this index is not");
        assertEquals(StrategyApproval.State.PAPER, StrategyApproval.scalper(l, "v", X, null, lim, 15).state(), "never traded there");
        assertEquals(StrategyApproval.State.PAPER, StrategyApproval.scalper(l.subList(0, 30), "v", N, null, lim, 15).state(), "15 on the index are not enough without 50 in total");
        // the kind of trade must have earned it too
        assertTrue(StrategyApproval.scalper(l, "v", N, "PULLBACK", lim, 15).approved());
        assertEquals(StrategyApproval.State.PAPER, StrategyApproval.scalper(l, "v", N, "RETEST", lim, 15).state(), "no retest yet");
        for (int i = 0; i < 70; i++) if (i % 7 < 5) l.get(i).pnlInr = i % 2 == 0 ? 700 : -50; // NIFTY as a whole still wins, its pullbacks lose
        assertTrue(StrategyApproval.scalper(l, "v", N, "BREAKOUT", lim, 15).approved());
        assertEquals(StrategyApproval.State.SUSPENDED, StrategyApproval.scalper(l, "v", N, "PULLBACK", lim, 15).state());
        l.get(0).family = "RANGE"; assertEquals(69, StrategyApproval.plainCalls(l, "v").size(), "range trades are paper only"); l.get(0).family = "BREAKOUT";
        l.forEach(s -> s.direction = "PE");
        assertEquals(0, StrategyApproval.plainCalls(l, "v").size(), "puts are paper only and prove nothing about calls");
        l.forEach(s -> { s.direction = "CE"; s.setup = "RECLAIM"; }); assertEquals(0, StrategyApproval.plainCalls(l, "v").size());
        l.forEach(s -> { s.setup = null; s.borrowedPremium = true; }); assertEquals(0, StrategyApproval.plainCalls(l, "v").size(), "could not have been a real order");
    }

    @Test void realMoneyNeedsEnoughGoodVerifiedTrades() {
        var lim = new StrategyApproval.Limits(50, 10, 1.3, 6000, 10);
        assertEquals(StrategyApproval.State.PAPER, StrategyApproval.judge(record(49, i -> 100), lim).state());
        assertEquals(StrategyApproval.State.APPROVED, StrategyApproval.judge(record(50, i -> i % 2 == 0 ? 300 : -150), lim).state());
        assertEquals(StrategyApproval.State.SUSPENDED, StrategyApproval.judge(record(50, i -> i % 2 == 0 ? 160 : -150), lim).state(), "profit factor too low");
        assertEquals(StrategyApproval.State.SUSPENDED, StrategyApproval.judge(record(60, i -> i < 50 ? 500 : -100), lim).state(), "the latest ten lost");
        var stale = record(60, i -> 300); stale.forEach(s -> s.exitStale = true);
        assertEquals(StrategyApproval.State.PAPER, StrategyApproval.judge(stale, lim).state(), "old quotes prove nothing");
        var scaled = record(60, i -> 300); scaled.forEach(s -> s.riskScale = 0.5);
        assertEquals(0, StrategyApproval.judge(scaled, lim).trades(), "half a lot cannot be bought");
        var oneDay = new ArrayList<ShadowTracker.Shadow>();
        for (int i = 0; i < 50; i++) { var s = t(0, 1, 300, false); oneDay.add(s); }
        assertEquals(StrategyApproval.State.PAPER, StrategyApproval.judge(oneDay, lim).state(), "one lucky day is not a record");
    }

    @Test void theTrailMustAlsoMakeMoreMoney() {
        var l = new ArrayList<ShadowTracker.Shadow>();
        for (int i = 0; i < 20; i++) { var s = t(i, 0.2, 100, false); s.trailTracked = true; s.rTrail = 0.5; s.trailPnlKnown = true; s.trailPnlInr = 90; l.add(s); }
        assertFalse(ExitPolicy.evidence(l).proven(), "more R but fewer rupees");
        l.forEach(s -> s.trailPnlInr = 140);
        assertTrue(ExitPolicy.evidence(l).proven());
        assertEquals(20, ExitPolicy.evidence(l, "scalper").tracked());
        assertEquals(0, ExitPolicy.evidence(l, "rules").tracked());
    }

    @Test void thePilotMayNotPickAStrategyThatLosesMoney() {
        assertEquals(List.of("auto", "index-calls", "orb", "scalp"), AiPilotRunner.eligible(0, java.util.Map.of()));
        var by = java.util.Map.of("Scalp call", java.util.Map.of("verified", 12, "netInr", -900.0), "Opening-range breakout", java.util.Map.of("verified", 9, "netInr", -900.0));
        assertEquals(List.of("auto", "index-calls", "orb"), AiPilotRunner.eligible(1, by));
    }

    @Test void savedTradesFromOlderVersionsStillLoad() throws Exception {
        var m = new com.fasterxml.jackson.databind.ObjectMapper().configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        var s = m.readValue("{\"symbol\":\"X\",\"status\":\"CLOSED\",\"r\":1.0,\"pnlInr\":50,\"pnlKnown\":true}", ShadowTracker.Shadow.class);
        assertNull(s.version); assertNull(s.confidence); assertEquals(1.0, s.riskScale, 1e-9);
        assertEquals(50.0, ShadowTracker.netInr(s), 1e-9);
        var l = m.readValue("{\"symbol\":\"NIFTY\",\"decision\":\"SKIP\",\"spot\":100,\"atr1\":5}", SkipTracker.Look.class);
        assertNull(l.verdict);
        var sc = m.readValue("{\"variantId\":\"a\",\"label\":\"b\",\"trainScore\":1.0}", StrategyFinder.Score.class);
        assertEquals("a", sc.variantId()); assertNull(sc.folds());
        assertTrue(m.writeValueAsString(new StrategyFinder.Score("a", "b", null, null, null, 1, List.of(0.1))).contains("folds"));
    }
}
