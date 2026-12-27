package com.marketai.ai;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AiCapTest {
    @Test void zeroMeansNoLimit() {
        assertTrue(AiTrader.allowed(1_000_000, 0, false));
        assertTrue(AiTrader.allowed(1_000_000, 0, true));
    }

    @Test void backgroundAgentsStopAtSeventyPercentButTheJudgeKeepsGoing() {
        assertTrue(AiTrader.allowed(279, 400, false));
        assertFalse(AiTrader.allowed(280, 400, false));
        assertTrue(AiTrader.allowed(280, 400, true));
        assertTrue(AiTrader.allowed(399, 400, true));
        assertFalse(AiTrader.allowed(400, 400, true));
    }
}
