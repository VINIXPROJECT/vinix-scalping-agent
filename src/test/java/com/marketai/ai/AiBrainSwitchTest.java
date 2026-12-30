package com.marketai.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.phase4.NoJournal;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** One switch decides who makes the trading decisions: your own agents or Claude. */
class AiBrainSwitchTest {
    static final class Memory extends NoJournal { final Map<String, Object> m = new HashMap<>(); @Override public void save(String id, Object v) { m.put(id, v); } @SuppressWarnings("unchecked") @Override public <X> Optional<X> load(String id, Class<X> t) { return Optional.ofNullable((X) m.get(id)); } }
    static AiTrader ai(String provider, String claudeKey, Memory j) { return new AiTrader(provider, "", "gpt", claudeKey, "claude-test", 20, new ObjectMapper(), j); }

    @Test void switchesBothWaysAndOwnAgentsStayOnPaper() throws Exception {
        var j = new Memory(); var ai = ai("LOCAL", "sk-test", j); assertEquals("OWN", ai.brain()); assertTrue(ai.local());
        ai.setMode(AiTrader.Mode.OFF); long before=ai.brainChanges(); ai.setBrain("CLAUDE"); assertEquals("CLAUDE", ai.brain()); assertFalse(ai.local()); assertTrue(ai.configured()); assertEquals(before+1, ai.brainChanges()); assertEquals(AiTrader.Mode.OFF, ai.mode());
        assertThrows(IllegalStateException.class, ()->ai.setMode(AiTrader.Mode.LIVE)); ai.setMode(AiTrader.Mode.SHADOW); ai.setBrain("OWN"); assertEquals("OWN", ai.brain()); assertTrue(ai.local()); assertEquals(AiTrader.Mode.SHADOW, ai.mode(), "your own agents never place real orders");
        long generation=ai.brainChanges(); ai.setBrain("own"); assertEquals(generation, ai.brainChanges(), "the same choice again changes nothing");
    }
    @Test void claudeNeedsItsKey() {
        var ai = ai("LOCAL", "", new Memory()); assertThrows(IllegalStateException.class, () -> ai.setBrain("CLAUDE")); assertEquals("OWN", ai.brain()); assertFalse(ai.claudeReady());
        assertThrows(IllegalArgumentException.class, () -> ai.setBrain("maybe"));
    }
    @Test void theChoiceSurvivesARestart() {
        var j = new Memory(); ai("LOCAL", "sk-test", j).setBrain("CLAUDE"); assertEquals("CLAUDE", ai("LOCAL", "sk-test", j).brain(), "the switch wins over the setting");
        assertEquals("CLAUDE", ai("LOCAL", "", j).brain(), "without the key a saved Claude choice does not silently fall back");
        var k = new Memory(); var hybrid = ai("HYBRID", "sk-test", k); hybrid.setBrain("CLAUDE"); hybrid.setBrain("OWN"); assertFalse(hybrid.hybrid(), "pure own never requests a paid hybrid comparison");
    }
    @Test void commodityQuestionsGoOnlyToClaude() { var ai = ai("LOCAL", "sk-test", new Memory()); assertNull(ai.commodityDecision(Map.of("x", 1)), "own agents: no paid call"); }
}
