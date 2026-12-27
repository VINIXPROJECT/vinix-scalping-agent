package com.marketai.strategy;

import com.marketai.ai.AiTrader;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RuleResearcherTest {
    @Test void proposalsAreClampedIntoTheAllowedBox() {
        var p = AiTrader.cleanProposal("BOUNCE", 9.0, 100, 2000, 99, 5, 9, "x".repeat(500));
        assertEquals("bounce", p.family());
        assertEquals(3.0, p.target(), "target capped at 3.0");
        assertEquals(9 * 60 + 20, p.startMinute(), "no entries before 09:20");
        assertEquals(14 * 60 + 30, p.endMinute(), "no entries after 14:30");
        assertEquals(12, p.drop());
        assertEquals(15, p.lookback());
        assertEquals(4, p.touches());
        assertEquals(200, p.why().length());
        var q = AiTrader.cleanProposal("range", 0.1, 9 * 60 + 45, 9 * 60 + 50, 1, 47, 1, "");
        assertEquals(1.0, q.target());
        assertTrue(q.endMinute() - q.startMinute() >= 60, "the entry window is at least an hour");
        assertEquals(2, q.touches());
        assertEquals(3, q.drop());
        assertEquals(0, q.lookback() % 5, "lookback in steps of 5");
    }

    @Test void onlyTheTwoCallsOnlyRuleTypesAreAllowed() {
        assertNull(AiTrader.cleanProposal("orb", 1.5, 600, 800, 6, 30, 2, ""));
        assertNull(AiTrader.cleanProposal("sell-puts", 1.5, 600, 800, 6, 30, 2, ""));
        assertNull(AiTrader.cleanProposal("", 1.5, 600, 800, 6, 30, 2, ""));
        assertNull(AiTrader.cleanProposal(null, 1.5, 600, 800, 6, 30, 2, ""));
    }

    @Test void proposalsBecomeCallsOnlyRulesWithStableIds() {
        var b = AiTrader.cleanProposal("bounce", 1.5, 10 * 60, 14 * 60, 6, 30, 2, "");
        var r = AiTrader.cleanProposal("range", 1.0, 10 * 60, 14 * 60, 6, 30, 3, "");
        var vb = RuleResearcher.build(b);
        var vr = RuleResearcher.build(r);
        assertTrue(vb.callsOnly());
        assertTrue(vr.callsOnly());
        assertEquals(RuleResearcher.id(b), vb.id());
        assertEquals(vb.id(), RuleResearcher.build(b).id(), "same proposal, same id: it is never tried twice");
        assertNotEquals(vb.id(), vr.id());
        assertTrue(vb.label().startsWith("AI rule:"));
        assertTrue(vr.label().contains("10:00-14:00"));
    }

    @Test void theBarRisesWithTheNumberOfRulesTried() {
        assertEquals(0.0, RuleResearcher.pfExtra(0));
        assertEquals(0.0, RuleResearcher.pfExtra(49));
        assertEquals(0.02, RuleResearcher.pfExtra(50), 1e-9);
        assertEquals(0.06, RuleResearcher.pfExtra(150), 1e-9);
        assertEquals(0.15, RuleResearcher.pfExtra(100000), 1e-9, "capped");
    }

    @Test void paperRecordDecidesConfirmedOrRetired() {
        assertNull(RuleResearcher.verdictFor(19, 5.0, 5000), "needs 20 closed paper trades");
        assertEquals("CONFIRMED", RuleResearcher.verdictFor(20, 1.2, 800));
        assertEquals("RETIRED", RuleResearcher.verdictFor(20, -0.5, -300));
        assertEquals("RETIRED", RuleResearcher.verdictFor(25, 2.0, -50), "positive in R but not in rupees after charges: not confirmed");
        assertEquals("RETIRED", RuleResearcher.verdictFor(25, 0.0, 100), "zero R is not an edge");
    }

    @Test void aRandomMarketPassesNeitherTheFinderNorTheResearcherBar() {
        var bars = StrategyFinderTest.randomWalk(45, 11);
        var w = StrategyFinder.window(bars);
        int passed = 0;
        for (double drop : new double[]{3, 6, 9, 12}) for (double tr : new double[]{1.0, 1.5, 2.0, 3.0}) {
            var p = AiTrader.cleanProposal("bounce", tr, 9 * 60 + 45, 14 * 60 + 30, (int) drop, 30, 2, "");
            var v = RuleResearcher.build(p);
            var sc = StrategyFinder.evaluate("NSE_INDEX|Nifty 50", bars, v, 15 * 60 + 15, 0.005, 2.4, w.cutoff(), w.lastMonth());
            if (StrategyFinder.rejection(sc, "NIFTY", RuleResearcher.pfExtra(100)) == null) passed++;
        }
        assertEquals(0, passed, "with no edge in the data, no AI-proposed rule may pass");
    }

    @Test void windowSplitsTrainingUnseenAndNewestMonth() {
        var w = StrategyFinder.window(StrategyFinderTest.randomWalk(45, 3));
        assertTrue(w.cutoff().isAfter(w.from()));
        assertTrue(w.to().isAfter(w.cutoff()));
        assertFalse(w.lastMonth().isBefore(w.from()));
    }
}
