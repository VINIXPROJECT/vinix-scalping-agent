package com.marketai.strategy;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ScoreboardGroupTest {
    @Test void scalperIdeasAndRulesAreSeparated() {
        assertEquals("scalper", ShadowTracker.groupOf("AI scalp"));
        assertEquals("scalper", ShadowTracker.groupOf("AI scalp (too big)"));
        assertEquals("ideas", ShadowTracker.groupOf("AI idea (too big)"));
        assertEquals("ideas", ShadowTracker.groupOf("AI idea"));
        assertEquals("rules", ShadowTracker.groupOf("Second tier: Range scalp at support (calls)"));
        assertEquals("rules", ShadowTracker.groupOf(null));
    }
}
