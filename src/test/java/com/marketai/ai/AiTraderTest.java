package com.marketai.ai;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AiTraderTest {
    static AiTrader.Idea idea(String dir, double stop, double target, int minutes) {
        return new AiTrader.Idea("NIFTY", dir, stop, target, minutes, 0.6, "test");
    }

    @Test void ideasMustHaveSaneLevels() {
        double spot = 26000, atr = 20;
        assertNull(AiTrader.invalid(idea("CE", 25980, 26040, 60), spot, atr), "valid call: risk 20, reward 40");
        assertNull(AiTrader.invalid(idea("PE", 26015, 25970, 30), spot, atr), "valid put: risk 15, reward 30");
        assertNotNull(AiTrader.invalid(idea("CE", 26010, 26040, 60), spot, atr), "stop above price for a call");
        assertNotNull(AiTrader.invalid(idea("CE", 25980, 26020, 60), spot, atr), "reward only 1x the risk");
        assertNotNull(AiTrader.invalid(idea("CE", 25900, 26300, 60), spot, atr), "risk 5x the normal range");
        assertNotNull(AiTrader.invalid(idea("CE", 25996, 26010, 60), spot, atr), "risk 0.2x the normal range");
        assertNotNull(AiTrader.invalid(idea("CE", 25980, 26040, 300), spot, atr), "time limit too long");
        assertNotNull(AiTrader.invalid(idea("BUY", 25980, 26040, 60), spot, atr), "unknown direction");
        assertNotNull(AiTrader.invalid(idea("CE", Double.NaN, 26040, 60), spot, atr), "missing stop");
    }

    @Test void aiCanOnlyTightenNeverWiden() {
        // call: entry 100, stop 90, target 120
        assertArrayEquals(new double[]{94, 112}, AiTrader.tightened(true, 100, 90, 120, 94.0, 112.0), 1e-9);
        assertArrayEquals(new double[]{90, 120}, AiTrader.tightened(true, 100, 90, 120, 85.0, 130.0), 1e-9, "wider stop and target ignored");
        assertArrayEquals(new double[]{90, 120}, AiTrader.tightened(true, 100, 90, 120, 97.0, null), 1e-9, "stop closer than half the risk ignored");
        assertArrayEquals(new double[]{94, 120}, AiTrader.tightened(true, 100, 90, 120, 94.0, 103.0), 1e-9, "target below 1R of the new risk ignored");
        // put: entry 100, stop 110, target 80
        assertArrayEquals(new double[]{106, 90}, AiTrader.tightened(false, 100, 110, 80, 106.0, 90.0), 1e-9);
        assertArrayEquals(new double[]{110, 80}, AiTrader.tightened(false, 100, 110, 80, 115.0, 70.0), 1e-9);
    }

    static Map<String, Object> group(int count, int wins, double totalR, double pnl) {
        return new LinkedHashMap<>(Map.of("count", count, "wins", wins, "totalR", totalR, "totalPnlInr", pnl));
    }

    @Test void decisionsAreFiledUnderIndicesOrStocks() {
        assertEquals("indices", AiTrader.groupOf("NIFTY", "stocks"));
        assertEquals("indices", AiTrader.groupOf("banknifty", "stocks"));
        assertEquals("indices", AiTrader.groupOf("SENSEX", "stocks"));
        assertEquals("stocks", AiTrader.groupOf("TCS", "indices"));
        assertEquals("stocks", AiTrader.groupOf("BHARTIARTL", "indices"));
        assertEquals("indices", AiTrader.groupOf("-", "indices"), "no underlying: filed under the group in focus");
        assertEquals("stocks", AiTrader.groupOf(null, "stocks"));
        assertEquals("stocks", AiTrader.groupOf("", "stocks"));
    }

    @Test void thePilotMayOnlyPickAutoOrbOrScalp() {
        assertEquals("auto", AiTrader.parsePick(" AUTO ", "reason").mode());
        assertEquals("orb", AiTrader.parsePick("orb", "x").mode());
        assertEquals("scalp", AiTrader.parsePick("scalp", "x").mode());
        assertEquals("index-calls", AiTrader.parsePick("Index-Calls", "x").mode());
        assertNull(AiTrader.parsePick("debit-spread", "x"), "spreads are advice only, never picked");
        assertNull(AiTrader.parsePick("momentum", "x"));
        assertNull(AiTrader.parsePick("", "x"));
        assertNull(AiTrader.parsePick(null, "x"));
        assertEquals(400, AiTrader.parsePick("auto", "y".repeat(900)).reason().length(), "long reasons are cut");
    }

    @Test void paperOnlyIdeasAreNeverLiveAndNeverFeedTheRuleGuard() {
        var ai = new AiTrader("", "test-model", 10, new com.fasterxml.jackson.databind.ObjectMapper(), null);
        var by = new LinkedHashMap<String, Object>();
        by.put(AiTrader.BIG, group(40, 30, 40.0, 9000));
        var r = ai.readiness(Map.of("byStrategy", by));
        assertEquals(4, r.size(), "a fourth row for ideas that were too big");
        assertFalse(r.get(3).ready(), "paper-only ideas can never switch anything live: " + r.get(3).why());
        assertFalse(r.get(2).ready(), "sized ideas are counted separately");
        assertTrue(AiTrader.isIdea(AiTrader.BIG) && AiTrader.isIdea(AiTrader.IDEA), "both kinds are the AI's own ideas");
        assertFalse(AiTrader.isIdea(AiTrader.TOOK), "rule signals the AI took are rule trades");
    }

    @Test void liveNeedsAProvenShadowRecord() {
        var ai = new AiTrader("", "test-model", 10, new com.fasterxml.jackson.databind.ObjectMapper(), null); // no journal: saving is skipped safely
        assertEquals(AiTrader.Mode.OFF, ai.mode(), "no OpenAI key: off");
        var by = new LinkedHashMap<String, Object>();
        by.put(AiTrader.TOOK, group(12, 7, 3.0, 2000));
        var r = ai.readiness(Map.of("byStrategy", by));
        assertFalse(r.get(0).ready(), "12 trades is not enough: " + r.get(0).why());
        by.put(AiTrader.TOOK, group(25, 12, 5.0, 4000));
        by.put(AiTrader.SKIPPED, group(15, 9, 6.0, 5000));
        r = ai.readiness(Map.of("byStrategy", by));
        assertFalse(r.get(0).ready(), "its picks (0.20R) did not beat what it skipped (0.40R): " + r.get(0).why());
        by.put(AiTrader.SKIPPED, group(15, 4, -3.0, -2500));
        r = ai.readiness(Map.of("byStrategy", by));
        assertTrue(r.get(0).ready(), r.get(0).why());
        by.put(AiTrader.IDEA, group(30, 10, -2.0, -1200));
        r = ai.readiness(Map.of("byStrategy", by));
        assertFalse(r.get(2).ready(), "losing ideas stay in shadow: " + r.get(2).why());
        assertFalse(ai.judgeLive(Map.of("byStrategy", by)), "mode is OFF, so nothing is live even when proven");
        assertThrows(IllegalStateException.class, () -> ai.setMode(AiTrader.Mode.SHADOW), "needs an OpenAI key");
    }

    @Test void withoutRequiredProofTheJudgeIsNotHeldBack() throws Exception {
        var ai = new AiTrader("", "test-model", 10, new com.fasterxml.jackson.databind.ObjectMapper(), null);
        var by = new LinkedHashMap<String, Object>();
        by.put(AiTrader.TOOK, group(3, 1, -1.0, -500)); // far from proven
        var stats = Map.<String, Object>of("byStrategy", by);
        assertFalse(ai.requireProof(), "default: the 20-trade proof is not required");
        assertTrue(ai.proofMet(stats));
        var f = AiTrader.class.getDeclaredField("requireProof"); f.setAccessible(true); f.setBoolean(ai, true);
        assertFalse(ai.proofMet(stats), "with the proof required, 3 losing trades do not clear the judge");
        by.put(AiTrader.TOOK, group(25, 12, 5.0, 4000));
        assertTrue(ai.proofMet(Map.of("byStrategy", by)));
    }

    @Test void jsonIsFoundInsideProseOrCodeFences() {
        assertEquals("{\"decision\":\"SKIP\"}", AiTrader.jsonObject("Here you go:\n```json\n{\"decision\":\"SKIP\"}\n```"));
        assertEquals("{\"a\":{\"b\":1}}", AiTrader.jsonObject("{\"a\":{\"b\":1}}"));
        assertNull(AiTrader.jsonObject("I cannot decide."));
        assertNull(AiTrader.jsonObject(null));
    }

    @Test void aiTargetsMustBeOrderedOnTheProfitSideAndNotBeyondTheRuleTarget() {
        // long: entry 100, stop 98 (risk 2), rule target 106
        assertArrayEquals(new double[]{103, 106}, AiTrader.validTargets(true, 100, 98, 106, 103.0, 106.0), 1e-9);
        assertArrayEquals(new double[]{101, 104}, AiTrader.validTargets(true, 100, 98, 106, 101.0, 104.0), 1e-9);
        assertNull(AiTrader.validTargets(true, 100, 98, 106, 103.0, 108.0), "target 2 beyond the rule target");
        assertNull(AiTrader.validTargets(true, 100, 98, 106, 100.4, 104.0), "target 1 closer than 0.3R");
        assertNull(AiTrader.validTargets(true, 100, 98, 106, 104.0, 103.0), "target 2 not beyond target 1");
        assertNull(AiTrader.validTargets(true, 100, 98, 106, 99.0, 104.0), "target 1 on the loss side");
        assertNull(AiTrader.validTargets(true, 100, 98, 106, null, 104.0), "missing target");
        // short: entry 100, stop 102, rule target 94
        assertArrayEquals(new double[]{97, 94}, AiTrader.validTargets(false, 100, 102, 94, 97.0, 94.0), 1e-9);
        assertNull(AiTrader.validTargets(false, 100, 102, 94, 103.0, 94.0), "short target above the entry");
    }

    @Test void postmortemAnswerIsCleanedUp() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper().readTree("{\"summary\":\"All three chased the breakout.\",\"trades\":[{\"id\":\"a\",\"cause\":\"Entered 0.6R late\",\"avoidable\":true},{\"id\":\"zzz\",\"cause\":\"unknown id\",\"avoidable\":false},{\"id\":\"b\",\"cause\":\"\",\"avoidable\":true}],\"changes\":[\"one\",\"two\",\"three\",\"four\"]}");
        var pm = AiTrader.parsePostmortem(json, java.util.Set.of("a", "b"));
        assertEquals("All three chased the breakout.", pm.summary());
        assertEquals(1, pm.trades().size());
        assertEquals("a", pm.trades().get(0).id());
        assertTrue(pm.trades().get(0).avoidable());
        assertEquals(3, pm.changes().size());
        assertNull(AiTrader.parsePostmortem(new com.fasterxml.jackson.databind.ObjectMapper().readTree("{\"summary\":\"\"}"), java.util.Set.of("a")));
        assertNull(AiTrader.parsePostmortem(null, java.util.Set.of("a")));
    }

    @Test void studyAnswerIsCleanedUp() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper().readTree("{\"marketView\":\"Choppy, banks lead.\",\"focus\":[{\"underlying\":\"HDFCBANK\",\"side\":\"up\",\"rule\":\"Scalp\",\"why\":\"strong\"},{\"underlying\":\"\",\"side\":\"UP\",\"why\":\"no name\"},{\"underlying\":\"SBIN\",\"side\":\"sideways\",\"why\":\"x\"}],\"avoid\":[{\"what\":\"Trading after 13:00\",\"why\":\"losses cluster\"},{\"what\":\"\"}],\"ruleNotes\":[\"a\",\"b\",\"c\",\"d\",\"e\"],\"nextSession\":\"Fewer trades.\",\"caveats\":\"thin data\"}");
        var st = AiTrader.parseStudy(json);
        assertEquals("Choppy, banks lead.", st.marketView());
        assertEquals(2, st.focus().size());
        assertEquals("UP", st.focus().get(0).side());
        assertEquals("EITHER", st.focus().get(1).side());
        assertEquals(1, st.avoid().size());
        assertEquals(4, st.ruleNotes().size());
        assertNull(AiTrader.parseStudy(new com.fasterxml.jackson.databind.ObjectMapper().readTree("{\"marketView\":\"\"}")));
        assertNull(AiTrader.parseStudy(null));
    }

    @Test
    void anUnusableAnswerIsRetriedButKeyAndLimitProblemsAreNot() {
        assertTrue(AiTrader.retryable(""));
        assertTrue(AiTrader.retryable(null));
        assertTrue(AiTrader.retryable("no JSON in the answer"));
        assertFalse(AiTrader.retryable("401 Unauthorized"));
        assertFalse(AiTrader.retryable("Daily AI limit reached"));
    }
}
