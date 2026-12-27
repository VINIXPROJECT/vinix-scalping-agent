package com.marketai.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.strategy.AgentScore;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class CrewBrainTest {
    private static final ObjectMapper M = new ObjectMapper();
    private final Instant now = Instant.parse("2026-12-23T04:30:00Z");

    @Test
    void briefKeepsOnlyKnownSymbolsAndCapsTheList() throws Exception {
        var json = M.readTree("{\"summary\":\"Gap day\",\"watchOut\":[{\"symbol\":\"RELIANCE\",\"why\":\"results\"},{\"symbol\":\"FAKE\",\"why\":\"x\"},{\"symbol\":\"RELIANCE\",\"why\":\"again\"}],\"sitOut\":[{\"symbol\":\"NIFTY\",\"why\":\"chop\"}]}");
        var b = CrewBrain.parseBrief(json, Set.of("RELIANCE", "NIFTY"), now);
        assertEquals(1, b.watchOut().size());
        assertEquals("RELIANCE", b.watchOut().get(0).symbol());
        assertEquals(1, b.sitOut().size());
        var many = new StringBuilder("{\"watchOut\":[");
        var known = new HashSet<String>();
        for (int i = 0; i < 12; i++) { known.add("S" + i); many.append(i > 0 ? "," : "").append("{\"symbol\":\"S").append(i).append("\",\"why\":\"w\"}"); }
        many.append("]}");
        assertEquals(CrewBrain.MAX_NOTES, CrewBrain.parseBrief(M.readTree(many.toString()), known, now).watchOut().size());
        assertNull(CrewBrain.parseBrief(null, known, now));
    }

    @Test
    void aPickMustBeOneOfTheReadySetups() throws Exception {
        var cands = List.<Map<String, Object>>of(Map.of("symbol", "NIFTY"), Map.of("symbol", "TCS"));
        assertEquals("TCS", CrewBrain.parsePick(M.readTree("{\"pick\":\"TCS\",\"reason\":\"clean\"}"), cands, now).symbol());
        assertNull(CrewBrain.parsePick(M.readTree("{\"pick\":\"INFY\",\"reason\":\"not ready\"}"), cands, now));
        assertNull(CrewBrain.parsePick(null, cands, now));
    }

    @Test
    void aSkipIsFollowedOnlyWithProof() {
        var shadow = CrewBrain.Mode.SHADOW; var live = CrewBrain.Mode.LIVE;
        for (var s : AgentScore.State.values()) {
            boolean helps = s == AgentScore.State.HELPS;
            assertEquals(helps, CrewBrain.skipActs(shadow, true, true, () -> s), "paper: " + s);
            assertEquals(helps, CrewBrain.skipActs(shadow, false, true, () -> s), "paper needs proof even when real trading does not ask for it: " + s);
            assertFalse(CrewBrain.skipActs(shadow, true, false, () -> s), "real orders on but the crew only watches: " + s);
            assertEquals(helps, CrewBrain.skipActs(live, true, false, () -> s), "Semi and Full: " + s);
            assertTrue(CrewBrain.skipActs(live, false, false, () -> s), "proof switched off: " + s);
            assertFalse(CrewBrain.skipActs(CrewBrain.Mode.OFF, false, true, () -> s));
        }
    }

    @Test
    void paperTakesTheHuntersPickFirstUntilItClearlyCostsMoney() {
        var shadow = CrewBrain.Mode.SHADOW; var live = CrewBrain.Mode.LIVE;
        assertTrue(CrewBrain.pickActs(shadow, true, true, () -> AgentScore.State.LEARNING));
        assertTrue(CrewBrain.pickActs(shadow, true, true, () -> AgentScore.State.UNCLEAR));
        assertFalse(CrewBrain.pickActs(shadow, true, true, () -> AgentScore.State.COSTS));
        assertFalse(CrewBrain.pickActs(shadow, true, false, () -> AgentScore.State.HELPS), "real orders on: nothing changes in Shadow");
        assertFalse(CrewBrain.pickActs(live, true, false, () -> AgentScore.State.LEARNING), "real orders wait for proof");
        assertTrue(CrewBrain.pickActs(live, true, false, () -> AgentScore.State.HELPS));
        assertFalse(CrewBrain.pickActs(CrewBrain.Mode.OFF, false, true, () -> AgentScore.State.HELPS));
    }

    @Test
    void anAgentCanBeSwitchedOffByItself() {
        var b = new CrewBrain(null, CrewBrain.Mode.SHADOW, 60);
        assertTrue(b.on(AgentScore.SCOUT));
        b.setOn(AgentScore.SCOUT, false);
        assertFalse(b.on(AgentScore.SCOUT));
        assertTrue(b.on(AgentScore.HUNTER));
        assertEquals("Switched off", b.scores(List.of(), true).get(0).get("now"));
        b.setOn(AgentScore.SCOUT, true);
        assertTrue(b.on(AgentScore.SCOUT));
        assertThrows(IllegalArgumentException.class, () -> b.setOn("Judge", false), "only the four");
    }

    @Test
    void theCrewLabelsNeverCountAsRuleTrades() {
        assertTrue(AiTrader.isIdea(CrewBrain.SKIP_PREFIX + "Scout: gap"));
        assertTrue(AiTrader.isIdea(CrewBrain.PICK_PREFIX + "clean"));
        assertTrue(AiTrader.isIdea(CrewBrain.PASSED_PREFIX + "NIFTY"));
    }

    @Test
    void anOffBrainOrAnUnreachableAiNeverSkipsAnything() {
        var off = new CrewBrain(null, CrewBrain.Mode.OFF, 60);
        assertFalse(off.active());
        assertNull(off.skipReason("NIFTY", now));
        assertNull(off.hunt(List.of(Map.of("symbol", "A", "direction", "CE"), Map.of("symbol", "B", "direction", "CE")), now));
        assertFalse(off.followSkip("Scout: gap", List.of(), true));
        assertFalse(off.followPick(List.of(), true));
        assertFalse(off.briefWanted());
        assertEquals(CrewBrain.Mode.SHADOW, CrewBrain.parseMode("nonsense"));
        assertEquals(CrewBrain.Mode.LIVE, CrewBrain.parseMode(" live "));
    }

    @Test
    void firstTodayAllowsOneCopyPerSetup() {
        var b = new CrewBrain(null, CrewBrain.Mode.SHADOW, 60);
        assertTrue(b.firstToday("skip|a"));
        assertFalse(b.firstToday("skip|a"));
        assertTrue(b.firstToday("skip|b"));
    }
}
