package com.marketai.ai;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AiResearchServiceTest {
    @Test void autoPicksClaudeWhenTheKeyIsSet() {
        assertEquals("CLAUDE", AiResearchService.validate("AUTO", true, "OLLAMA"));
        assertEquals("CLAUDE", AiResearchService.validate(" auto ", true, "OPENAI"));
    }

    @Test void autoFallsBackToTheOlderDefaultWithoutAKey() {
        assertEquals("OLLAMA", AiResearchService.validate("AUTO", false, "OLLAMA"));
        assertEquals("OPENAI", AiResearchService.validate("AUTO", false, "OPENAI"));
    }

    @Test void namedProvidersAreKeptAndUnknownOnesRefused() {
        assertEquals("CLAUDE", AiResearchService.validate("claude", false, "OLLAMA"));
        assertEquals("OLLAMA", AiResearchService.validate("OLLAMA", true, "OPENAI"));
        assertThrows(IllegalArgumentException.class, () -> AiResearchService.validate("GEMINI", true, "OPENAI"), "unknown provider");
    }
}
