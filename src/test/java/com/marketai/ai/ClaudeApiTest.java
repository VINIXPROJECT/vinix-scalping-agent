package com.marketai.ai;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** The request to Claude leaves room to think, and the answer is found behind the thinking. */
class ClaudeApiTest {
    @Test void everyRequestHasRoomToThinkAndNoOldSettings() {
        for (var job : ClaudeApi.Job.values()) {
            var b = ClaudeApi.body("claude-x", "rules", "data", 300, job.effort);
            assertTrue((int) b.get("max_tokens") >= 3300, job + " has too little room");
            assertEquals(Map.of("effort", job.effort), b.get("output_config"));
            assertFalse(b.containsKey("temperature")); assertFalse(b.containsKey("thinking"));
        }
        assertTrue((int) ClaudeApi.body("m", "s", "u", 900, "high").get("max_tokens") > (int) ClaudeApi.body("m", "s", "u", 900, "medium").get("max_tokens"));
    }

    @Test void theAnswerIsReadPastTheThinking() {
        var r = Map.of("stop_reason", "end_turn", "content", List.of(Map.of("type", "thinking", "thinking", "{not this}"), Map.of("type", "text", "text", "{\"ok\":"), Map.of("type", "text", "text", "true}")));
        assertEquals("{\"ok\":true}", ClaudeApi.text(r));
        assertFalse(ClaudeApi.cutOff(r));
        assertTrue(ClaudeApi.cutOff(Map.of("stop_reason", "max_tokens", "content", List.of())));
        assertTrue(ClaudeApi.refused(Map.of("stop_reason", "refusal")));
        assertEquals("", ClaudeApi.text(null));
    }

    @Test void anOlderModelIsAskedAgainWithoutTheEffortSetting() {
        assertFalse(ClaudeApi.effortRefused("old-model", 429, "effort"));
        assertFalse(ClaudeApi.effortRefused("old-model", 400, "max_tokens is wrong"));
        assertTrue(ClaudeApi.effortRefused("old-model", 400, "output_config.effort is not supported"));
        assertFalse(ClaudeApi.body("old-model", "s", "u", 100, "low").containsKey("output_config"));
        assertFalse(ClaudeApi.effortRefused("old-model", 400, "output_config.effort is not supported"), "only once, so it cannot go round for ever");
    }

    @Test void threeSlowAnswersOfSixCountAsSlow() {
        var s = new ClaudeApi.Stat();
        for (double t : new double[]{10, 30, 12, 31}) s.time(t);
        assertFalse(s.slow(25)); s.time(29); assertTrue(s.slow(25));
        for (int i = 0; i < 4; i++) s.time(9);
        assertFalse(s.slow(25), "old slow answers are forgotten");
    }

    @Test void theHealthTableListsEveryKindOfWork() {
        var ai = new AiTrader("", "m", 5, null, null);
        assertEquals(ClaudeApi.Job.values().length, ai.health().size());
        assertNull(ai.health().get(0).get("avgSeconds"), "nothing asked yet: no number is made up");
    }
}
