package com.marketai.flow;

import com.marketai.ai.AiTrader;
import com.marketai.strategy.ShadowTracker;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** The second paper scalper: needs four agreeing signs, is compared fairly, and is never counted anywhere else. */
class FlowScalperTest {
    static FlowSigns.Flow flow(int up, int down, int n) { var l = new ArrayList<FlowSigns.Sign>(); for (int i = 0; i < n; i++) l.add(new FlowSigns.Sign("s", i < up ? 1 : i < up + down ? -1 : 0)); return new FlowSigns.Flow(Integer.compare(up, down), up, down, l); }
    static ShadowTracker.Shadow trade(String strategy, String version, Instant at, double net) {
        var s = new ShadowTracker.Shadow(); s.strategy = strategy; s.version = version; s.created = at; s.closed = at.plusSeconds(300); s.status = "CLOSED"; s.outcome = "Target"; s.underlyingKey = "N"; s.symbol = "X";
        s.asTradedKnown = true; s.asTradedPnlInr = net; s.entry = 100; s.premiumStop = 90; s.quantity = 100; s.riskScale = 1; return s; // risk 1000
    }

    @Test void fourSignsMustPointTheTradesWay() {
        assertNull(FlowScalper.blocker(flow(4, 1, 5), false)); assertNotNull(FlowScalper.blocker(flow(4, 1, 5), true)); assertNull(FlowScalper.blocker(flow(0, 4, 4), true));
        assertNotNull(FlowScalper.blocker(flow(3, 0, 5), false)); assertNotNull(FlowScalper.blocker(flow(3, 0, 3), false), "three of three is not enough to know"); assertNotNull(FlowScalper.blocker(null, false), "unknown is never a yes");
    }

    @Test void groupedEvidenceAndFreshness() {
        var f=FlowSigns.read(new FlowSigns.Input(110,100.0,100.0,60.0,100.0,1000,10.0));
        assertEquals(3,FlowScalper.groups(f,false));
        assertEquals(0,FlowScalper.groups(f,true));
        assertNull(FlowScalper.entryBlocker(new FlowBoard.EntryFlow(f,.2,null),false));
        assertEquals("STALE_BOOK",FlowScalper.entryBlocker(new FlowBoard.EntryFlow(f,.2,"STALE_BOOK"),false));
        var now=Instant.now();assertTrue(FlowBoard.freshAt(now.minusSeconds(10),now,10));assertFalse(FlowBoard.freshAt(now.minusSeconds(11),now,10));assertFalse(FlowBoard.freshAt(now.plusSeconds(1),now,10));
    }

    @Test void itsTradesAreNeverCountedAsAnotherPosition() {
        assertTrue(ShadowTracker.isCrewCopy(AiTrader.FLOW_SCALP)); assertTrue(AiTrader.isIdea(AiTrader.FLOW_SCALP)); assertFalse(AiTrader.FLOW_SCALP.startsWith(AiTrader.SCALP));
    }

    @Test void onlyTheSameDaysAndRulesAreCompared() {
        var t = FlowTest.at(11, 0, 0); var before = t.minusSeconds(86400);
        var closed = List.of(trade(AiTrader.SCALP, "v", before, 900), trade(AiTrader.SCALP, "v", t.minusSeconds(3600), -500), trade(AiTrader.SCALP, "old", t, 700), trade(AiTrader.FLOW_SCALP, "v", t, 1000));
        var m = FlowScalper.compare(closed, List.of(), "v"); assertEquals("2026-12-28", m.get("since")); assertEquals("RESEARCH_ONLY", m.get("verdict"));
        var normal = (Map<?, ?>) m.get("normal"); assertEquals(1, normal.get("trades")); assertEquals(-500.0, normal.get("netInr")); var flow = (Map<?, ?>) m.get("flow"); assertEquals(1.0, (double) flow.get("perTradeR"), 1e-9);
        assertEquals(1L, FlowScalper.today(List.of(), closed, "N", t)); assertEquals(0L, FlowScalper.today(List.of(), closed, "B", t)); assertNull(FlowScalper.compare(List.of(), List.of(), "v").get("since"));
    }

    @Test void theVerdictNeedsEnoughTradesAndAClearGap() {
        var t = FlowTest.at(11, 0, 0); var normal = new ArrayList<ShadowTracker.Shadow>(); var same = new ArrayList<ShadowTracker.Shadow>(); var good = new ArrayList<ShadowTracker.Shadow>();
        for (int i = 0; i < 20; i++) { normal.add(trade(AiTrader.SCALP, "v", t, i % 2 == 0 ? 1000 : -1000)); same.add(trade(AiTrader.FLOW_SCALP, "v", t, i % 2 == 0 ? 1100 : -1000)); good.add(trade(AiTrader.FLOW_SCALP, "v", t, i % 5 == 0 ? -1000 : 1200)); }
        assertEquals("EARLY", FlowScalper.verdict(normal, good.subList(0, 19))); assertEquals("UNCLEAR", FlowScalper.verdict(normal, same)); assertEquals("BETTER", FlowScalper.verdict(normal, good)); assertEquals("WORSE", FlowScalper.verdict(good, normal));
    }
}
