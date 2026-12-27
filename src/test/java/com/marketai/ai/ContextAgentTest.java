package com.marketai.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.strategy.ShadowTracker.Shadow;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ContextAgentTest {
    static final Instant T0 = Instant.parse("2026-12-21T04:00:00Z");

    static ContextAgent.Label label(String key, long minutesAfterT0, String verdict, String lean) {
        return new ContextAgent.Label(T0.plusSeconds(60 * minutesAfterT0), key, key.toUpperCase(), verdict, lean, "test");
    }

    static Shadow trade(String key, String dir, long minutesAfterT0, double r) {
        var s = new Shadow();
        s.underlyingKey = key; s.direction = dir; s.created = T0.plusSeconds(60 * minutesAfterT0); s.r = r; s.status = "CLOSED";
        return s;
    }

    static ContextAgent.Group group(List<ContextAgent.Group> gs, String name) {
        return gs.stream().filter(g -> g.name().equals(name)).findFirst().orElseThrow();
    }

    @Test void signalIsMatchedToTheLabelThatWasCurrentWhenItAppeared() {
        var labels = List.of(label("N", 0, "GO", "UP"), label("N", 60, "SKIP", "DOWN"));
        var out = ContextAgent.outcomes(labels, List.of(trade("N", "CE", 30, 1.0), trade("N", "CE", 90, -1.0)));
        assertEquals(1, group(out.byVerdict(), "GO").count());
        assertEquals(1, group(out.byVerdict(), "SKIP").count());
        assertEquals(1.0, group(out.byVerdict(), "GO").avgR(), 1e-9);
        assertEquals(-1.0, group(out.byVerdict(), "SKIP").avgR(), 1e-9);
        assertEquals(2, out.matched());
    }

    @Test void staleOrFutureLabelsAreIgnored() {
        var labels = List.of(label("N", 0, "GO", "UP"), label("N", 600, "SKIP", "UP"));
        var out = ContextAgent.outcomes(labels, List.of(trade("N", "CE", 400, 1.0), trade("N", "CE", 30, 1.0)));
        assertEquals(1, group(out.byVerdict(), "No label").count(), "the 0 label is over 3 hours old at minute 400; the 600 label is in the future");
        assertEquals(1, group(out.byVerdict(), "GO").count());
        assertEquals(1, out.unmatched());
    }

    @Test void leanIsComparedWithTheSignalDirection() {
        var labels = List.of(label("N", 0, "GO", "UP"), label("B", 0, "GO", "DOWN"), label("X", 0, "GO", "NEUTRAL"));
        var out = ContextAgent.outcomes(labels, List.of(trade("N", "CE", 10, 1), trade("N", "PE", 10, -1), trade("B", "PE", 10, 1),
                trade("X", "CE", 10, 0.5), trade("Z", "CE", 10, 2)));
        assertEquals(2, group(out.byLean(), "With the lean").count());
        assertEquals(1, group(out.byLean(), "Against the lean").count());
        assertEquals(1, group(out.byLean(), "Neutral").count());
        assertEquals(1, group(out.byLean(), "No label").count());
    }

    @Test void readingNeedsEnoughDataBeforeItSaysAnything() {
        var labels = new ArrayList<ContextAgent.Label>();
        labels.add(label("N", 0, "GO", "UP"));
        var few = ContextAgent.outcomes(labels, List.of(trade("N", "CE", 10, 1)));
        assertTrue(few.reading().startsWith("Collecting data"));
    }

    static ContextAgent.Outcomes many(int goN, double goR, int skipN, double skipR) {
        var labels = List.of(label("G", 0, "GO", "UP"), label("S", 0, "SKIP", "UP"));
        var trades = new ArrayList<Shadow>();
        for (int i = 0; i < goN; i++) trades.add(trade("G", "CE", 10, goR));
        for (int i = 0; i < skipN; i++) trades.add(trade("S", "CE", 10, skipR));
        return ContextAgent.outcomes(labels, trades);
    }

    @Test void readingSaysWhetherSkipDaysWereWorse() {
        assertTrue(many(20, 0.5, 15, -0.3).reading().contains("may help"));
        assertTrue(many(20, 0.5, 15, 0.9).reading().contains("would not have helped"));
        assertTrue(many(30, 0.5, 3, -1).reading().startsWith("Not enough yet"));
    }

    /** An AI whose context answer we control. */
    static AiTrader fakeAi(List<AiTrader.Context> answer) {
        return new AiTrader("key", "model", 10, new ObjectMapper(), null) {
            @Override public List<Context> context(List<Map<String, Object>> snapshot, Map<String, Object> extras) { return answer; }
        };
    }

    static final List<Map<String, Object>> SNAP = List.of(Map.of("symbol", "NIFTY"), Map.of("symbol", "BANKNIFTY"));
    static final Map<String, String> KEYS = Map.of("NIFTY", "NSE_INDEX|Nifty 50", "BANKNIFTY", "NSE_INDEX|Nifty Bank");

    @Test void refreshKeepsOnlyUsableLabels() {
        var ai = fakeAi(List.of(new AiTrader.Context("nifty", "GO", "UP", "trend day"),
                new AiTrader.Context("BANKNIFTY", "MAYBE", "UP", "bad verdict"),
                new AiTrader.Context("FOO", "GO", "UP", "unknown symbol"),
                new AiTrader.Context("NIFTY", "CAUTION", "SIDEWAYS", "odd lean")));
        var agent = new ContextAgent(ai, null, null, 30);
        assertEquals(2, agent.refresh(SNAP, KEYS, T0));
        var latest = agent.latest();
        assertEquals(1, latest.size());
        assertEquals("NSE_INDEX|Nifty 50", latest.get(0).key());
        assertEquals("NEUTRAL", latest.get(0).lean(), "an unknown lean becomes NEUTRAL");
        assertNotNull(agent.labelAt("NSE_INDEX|Nifty 50", T0.plusSeconds(60)));
        assertNull(agent.labelAt("NSE_INDEX|Nifty 50", T0.minusSeconds(60)), "a label is not used before it existed");
    }

    @Test void noUsableAnswerIsReportedAndStoresNothing() {
        var agent = new ContextAgent(fakeAi(null), null, null, 30);
        assertEquals(-1, agent.refresh(SNAP, KEYS, T0));
        assertTrue(agent.latest().isEmpty());
    }

    @Test void switchedOffAgentMakesNoCall() {
        boolean[] called = {false};
        var ai = new AiTrader("key", "model", 10, new ObjectMapper(), null) {
            @Override public List<Context> context(List<Map<String, Object>> snapshot, Map<String, Object> extras) { called[0] = true; return List.of(); }
        };
        var agent = new ContextAgent(ai, null, null, 30);
        agent.setOn(false);
        assertFalse(agent.active());
        assertEquals(0, agent.refresh(SNAP, KEYS, T0));
        assertFalse(called[0]);
    }

    @Test void agentIsInactiveWhenTheAiTraderIsOff() {
        var ai = fakeAi(List.of());
        ai.setMode(AiTrader.Mode.OFF);
        assertFalse(new ContextAgent(ai, null, null, 30).active());
    }
}
