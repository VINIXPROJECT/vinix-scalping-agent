package com.marketai.strategy;

import com.marketai.ai.AiTrader;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The paper scalpers end a trade at its stop or its target, not after some minutes. The end of the trading day still ends everything. */
class NoTimeLimitTest {
    static final Instant T = Instant.parse("2026-12-30T08:00:00Z"), END = Instant.parse("2026-12-30T09:45:00Z"); // 13:30 and 15:15 in India
    static ShadowTracker.Shadow trade(boolean levelsOnly) { var s = new ShadowTracker.Shadow(); s.status = "OPEN"; s.created = T; s.levelsOnly = levelsOnly; s.timeStop = levelsOnly ? END : T.plusSeconds(720); s.followUntil = T.plusSeconds(720); return s; }

    @Test void itStaysOpenUntilALevelOrTheEndOfTheDay() {
        var s = trade(true); assertNull(ShadowTracker.over(s, T.plusSeconds(721), true)); assertNull(ShadowTracker.over(s, END.minusSeconds(1), true)); assertEquals("Day end", ShadowTracker.over(s, END, true)); assertEquals("Day end", ShadowTracker.over(s, T.plusSeconds(60), false), "the market has closed");
        assertEquals("Time stop", ShadowTracker.over(trade(false), T.plusSeconds(721), true), "the lab rules keep their limit"); assertNull(ShadowTracker.over(trade(false), T.plusSeconds(719), true));
    }
    @Test void aSoldOptionMakesRoomForTheNextTrade() {
        var s = trade(true); assertTrue(s.holding()); s.asTradedOutcome = "Premium stop"; assertFalse(s.holding(), "the index is still watched, but the trade is over"); assertNull(ShadowTracker.over(s, T.plusSeconds(700), true)); assertEquals("Sold", ShadowTracker.over(s, T.plusSeconds(720), true), "and not all day long");
        s = trade(true); s.status = "CLOSED"; assertFalse(s.holding());
        var b = trade(true); b.underlyingKey = "NSE_INDEX|Nifty Bank"; b.strategy = AiTrader.SCALP; assertTrue(ShadowTracker.otherIndexOpen(List.of(b), "NSE_INDEX|Nifty 50"), "one bet on the indices at a time"); assertFalse(ShadowTracker.otherIndexOpen(List.of(b), "NSE_INDEX|Nifty Bank"));
        b.asTradedOutcome = "Premium stop"; assertFalse(ShadowTracker.otherIndexOpen(List.of(b), "NSE_INDEX|Nifty 50"), "sold already: NIFTY may trade again");
    }
    @Test void thePlanEndsWithTheDay() {
        var sig = new OrbSetup.Signal(true, OrbSetup.Dir.PE, "x", 62_450, 0, 0, 20, 62_450, 62_488, 62_354, 38, T, T.plusSeconds(120), .7); var c = new OptionPicker.Candidate("NSE_FO|1", "BANKNIFTY 63000 PE", "PE", LocalDate.of(2027, 1, 25), 63_000, 30, 1149, 1150, -.6, 1000);
        var p = TradePlanner.plan(sig, c, .05, 50_000, 1_500, 1, com.marketai.autonomy.AgentRunner.NO_LIMIT_MINUTES, 15 * 60 + 15, T); assertTrue(p.ok(), p.reason()); assertEquals(END, p.timeStop());
    }
    @Test void onlyTheFiveScalpers() {
        for (var s : List.of(AiTrader.SCALP, AiTrader.FLOW_SCALP, AiTrader.LAB_VWAP, AiTrader.LAB_EMA, AiTrader.LAB_CROSS)) assertTrue(com.marketai.autonomy.AgentRunner.levelsOnly(s), s);
        for (var s : List.of(AiTrader.LAB_RULES, com.marketai.flow.FlowResearch.THREE, AiTrader.IDEA, "Breakout option")) assertFalse(com.marketai.autonomy.AgentRunner.levelsOnly(s), s);
    }
}
