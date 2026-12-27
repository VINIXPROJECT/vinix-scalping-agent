package com.marketai.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ExitWatchTest {
    private static final ObjectMapper M = new ObjectMapper();

    @Test void onlyAClearExitAnswerMeansExit() throws Exception {
        assertTrue(ExitWatch.wantsExit(M.readTree("{\"action\":\"EXIT\",\"reason\":\"lost VWAP\"}")));
        assertTrue(ExitWatch.wantsExit(M.readTree("{\"action\":\" exit \"}")));
        assertFalse(ExitWatch.wantsExit(M.readTree("{\"action\":\"HOLD\"}")));
        assertFalse(ExitWatch.wantsExit(M.readTree("{\"action\":\"CLOSE NOW\"}")));
        assertFalse(ExitWatch.wantsExit(M.readTree("{}")));
        assertFalse(ExitWatch.wantsExit(null));
    }

    @Test void theReasonIsClipped() throws Exception {
        String longText = "x".repeat(500);
        assertEquals(200, ExitWatch.reasonOf(M.readTree("{\"reason\":\"" + longText + "\"}")).length());
        assertEquals("", ExitWatch.reasonOf(null));
    }

    @Test void theTightenedStopSitsOnTheLosingSideOfThePrice() {
        assertTrue(ExitWatch.tightenedStop(true, 24000) > 24000);   // call: exits when the price is at or below the level
        assertTrue(ExitWatch.tightenedStop(false, 24000) < 24000);  // put: exits when the price is at or above the level
        assertEquals(24004.8, ExitWatch.tightenedStop(true, 24000), 0.001);
    }

    @Test void adviceIsJudgedAgainstTheOptionPriceLater() {
        assertEquals("right", ExitWatch.verdict(100, 90));
        assertEquals("wrong", ExitWatch.verdict(100, 110));
        assertEquals("neutral", ExitWatch.verdict(100, 100.2));
        assertEquals("unknown", ExitWatch.verdict(0, 90));
        assertEquals("unknown", ExitWatch.verdict(100, 0));
    }
}
