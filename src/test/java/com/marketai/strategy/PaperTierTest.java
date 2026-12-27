package com.marketai.strategy;

import com.marketai.ai.AiTrader;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class PaperTierTest {
    @Test void watchAndSecondTierTradesArePaperOnly() {
        assertTrue(AiTrader.isIdea(AiTrader.WATCH_PREFIX + "Opening range"), "watch rules never count toward live trading or the rule guard");
        assertTrue(AiTrader.isIdea(AiTrader.TIER2_PREFIX + "Scalp (calls)"));
        assertTrue(AiTrader.isIdea(AiTrader.BIG));
        assertFalse(AiTrader.isIdea("Opening range breakout"));
        assertFalse(AiTrader.isIdea(null));
    }

    @Test void secondTierRulesExistInTheGridAndAreCallsOnly() {
        var tier = StrategyFinder.secondTier();
        assertEquals(StrategyFinder.SECOND_TIER_IDS.size(), tier.size(), "every second-tier id must exist in the grid");
        for (var v : tier) assertTrue(v.callsOnly(), v.id());
    }

    @Test void theFinderNowCoversFortyStocks() {
        var names = Arrays.stream(StrategyFinder.DEFAULT_STOCKS.split(",")).map(String::trim).toList();
        assertEquals(40, names.size());
        assertEquals(names.size(), names.stream().distinct().count(), "no duplicates");
    }

    @Test void watchBarIsLooserThanTheApprovalBarButNeverNegative() {
        assertTrue(StrategyFinder.MIN_WATCH_UNSEEN_TRADES < StrategyFinder.MIN_UNSEEN_TRADES);
        assertTrue(StrategyFinder.MIN_WATCH_UNSEEN_PF >= 1.0, "a watch rule must still have made money on the unseen months");
        assertTrue(StrategyFinder.MIN_WATCH_UNSEEN_PF < StrategyFinder.MIN_UNSEEN_PF);
    }

    @Test void indicesGetExtraCallsOnlyRulesAndStocksDoNot() {
        assertEquals(14, StrategyFinder.INDEX_EXTRA.size());
        assertEquals(8, StrategyFinder.INDEX_EXTRA.stream().filter(v -> v.callsOnly()).count(), "the retest and put rules are never in the calls-only choice");
        assertEquals(StrategyFinder.GRID.size() + 14, StrategyFinder.gridFor("NSE_INDEX|Nifty 50").size());
        assertEquals(StrategyFinder.GRID.size(), StrategyFinder.gridFor("NSE_EQ|INE002A01018").size());
        var ids = new java.util.HashSet<String>();
        for (var v : StrategyFinder.INDEX_GRID) assertTrue(ids.add(v.id()), "duplicate id " + v.id());
        assertNotNull(StrategyFinder.variant("bounce-d4-t1.5"), "extra rules can be found by id");
    }

    @Test void indexCallsIsASelectableModeAndCountsAsAuto() {
        assertTrue(StrategyService.MODES.stream().anyMatch(m -> m.id().equals("index-calls")));
        assertTrue(AiTrader.PICKABLE.contains("index-calls"));
    }
}
