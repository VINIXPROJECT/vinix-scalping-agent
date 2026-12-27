package com.marketai.strategy;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Each agent's advice in rupees, and when that is enough to act on. */
class AgentScoreTest {
    static ShadowTracker.Shadow t(String strategy, double net) {
        var s = new ShadowTracker.Shadow();
        s.status = "CLOSED"; s.outcome = "Target"; s.strategy = strategy; s.direction = "CE"; s.quantity = 75; s.entry = 100;
        s.created = Instant.parse("2026-12-28T04:30:00Z"); s.closed = s.created.plusSeconds(600);
        s.pnlInr = net; s.pnlKnown = true;
        return s;
    }

    @Test void aSkippedLossIsMoneySaved() {
        var l = new ArrayList<ShadowTracker.Shadow>();
        for (int i = 0; i < 20; i++) l.add(t("Crew AI skip: Scout: gap", i % 4 == 0 ? 400 : -500));
        l.add(t("Crew AI skip: Strategist: chop", 900));
        var s = AgentScore.of(AgentScore.SCOUT, l);
        assertEquals(20, s.trades());
        assertEquals(-5500.0, s.withoutInr(), 1e-9);
        assertEquals(5500.0, s.helpInr(), 1e-9);
        assertEquals(AgentScore.State.HELPS, s.state());
        assertEquals(1, AgentScore.of(AgentScore.STRATEGIST, l).trades(), "each agent answers for itself");
        assertEquals(AgentScore.State.LEARNING, AgentScore.of(AgentScore.SCOUT, l.subList(0, 19)).state());
    }

    @Test void skippingWinnersCostsMoney() {
        var l = new ArrayList<ShadowTracker.Shadow>();
        for (int i = 0; i < 25; i++) l.add(t("Crew AI skip: Scout: gap", i % 4 == 0 ? -400 : 500));
        assertEquals(AgentScore.State.COSTS, AgentScore.of(AgentScore.SCOUT, l).state());
    }

    @Test void aSmallAverageAmongBigSwingsIsNotProof() {
        var help = new ArrayList<Double>();
        for (int i = 0; i < 20; i++) help.add(i % 2 == 0 ? 1000.0 : -900.0);
        assertEquals(AgentScore.State.UNCLEAR, AgentScore.judge(help));
    }

    @Test void aTradeWithoutACheckedPriceIsLeftOut() {
        var s = t("Crew AI skip: Scout: gap", -500); s.exitStale = true;
        assertEquals(0, AgentScore.of(AgentScore.SCOUT, List.of(s)).trades());
    }

    @Test void theHunterIsComparedWithTheSetupItPassedOver() {
        var pick = t("Crew AI pick: clean", 300); pick.pairId = "a";
        var other = t("Crew AI passed over: NIFTY", -200); other.pairId = "a";
        var alone = t("Crew AI pick: old one", 5000);
        var s = AgentScore.of(AgentScore.HUNTER, List.of(pick, other, alone));
        assertEquals(1, s.trades(), "a pick without its counterpart says nothing");
        assertEquals(-200.0, s.withoutInr(), 1e-9);
        assertEquals(300.0, s.withInr(), 1e-9);
        assertEquals(500.0, s.helpInr(), 1e-9);
    }

    @Test void theExitWatchIsComparedWithStayingIn() {
        var a = t("AI scalp", -900); a.exitAdvisedInr = -300.0;
        var b = t("AI took", 800); b.exitAdvisedInr = 100.0;
        var s = AgentScore.of(AgentScore.EXIT_WATCH, List.of(a, b, t("AI scalp", 700)));
        assertEquals(2, s.trades());
        assertEquals(-100.0, s.withoutInr(), 1e-9);
        assertEquals(-200.0, s.withInr(), 1e-9);
        assertEquals(-100.0, s.helpInr(), 1e-9);
    }

    @Test void onlyATradeThatIsStillRunningCanBeLeft() {
        var s = t("AI scalp", 0); s.status = "OPEN";
        assertTrue(ShadowTracker.canStillLeave(s));
        s.asTradedOutcome = "Premium stop";
        assertFalse(ShadowTracker.canStillLeave(s), "the option's own stop already ended it");
    }

    @Test void leavingWhenToldIsRecordedOnceAndNeverClosesTheTrade() {
        var tracker = new ShadowTracker(null, null);
        var id = java.util.UUID.randomUUID();
        tracker.track(id, "NIFTY CE", "NSE_FO|1", "NSE_INDEX|Nifty 50", "NIFTY", new TradePlanner.Plan(true, "", "NSE_FO|1", OrbSetup.Dir.CE, 100, 80, 130, 75, 1, 0.5,
                24500, 24470, 24560, 30, Instant.now().plusSeconds(1200)), "AI scalp");
        assertFalse(tracker.exitAdvice("someone else", 90, "lost VWAP", Instant.now()));
        assertFalse(tracker.exitAdvice(id.toString(), 0, "no price", Instant.now()));
        assertTrue(tracker.exitAdvice(id.toString(), 92, "lost VWAP", Instant.now()));
        assertFalse(tracker.exitAdvice(id.toString(), 120, "again", Instant.now()), "only the first time counts");
        var s = tracker.openTrades().get(0);
        assertEquals("OPEN", s.status);
        assertEquals(92.0, s.exitAdvisedPremium, 1e-9);
        assertTrue(s.exitAdvisedInr < -600, "8 points on 75, and the charges on top");
        assertNull(s.asTradedOutcome);
        assertEquals(0.0, s.r, 1e-9);
    }

    @Test void theCopiesNeverCountTwice() {
        for (String c : List.of("Crew AI skip: Scout: x", "Crew AI pick: x", "Crew AI passed over: x")) {
            assertTrue(ShadowTracker.isCrewCopy(c));
            assertEquals("crew", ShadowTracker.groupOf(c));
            assertEquals(0, PerformanceReport.build(List.of(t(c, 100)), "v").size());
            var s = t(c, 0); s.status = "OPEN"; s.underlyingKey = "NSE_INDEX|Nifty 50";
            assertFalse(ShadowTracker.otherIndexOpen(List.of(s), "NSE_INDEX|Nifty Bank"), "a copy must not block a trade on another index");
        }
        assertFalse(ShadowTracker.isCrewCopy("AI took"));
        assertFalse(ShadowTracker.isCrewCopy(null));
    }
}
