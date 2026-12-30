package com.marketai.strategy;

import org.junit.jupiter.api.Test;

import java.nio.file.*;

import static org.junit.jupiter.api.Assertions.*;

/** Every start is Paper. No environment variable may turn real orders on. */
class StartsInPaperTest {
    static String read(String p) throws Exception { return Files.readString(Path.of(p)); }

    @Test void nothingFromOutsideTurnsRealOrdersOn() throws Exception {
        String ledger = read("src/main/java/com/marketai/broker/ExecutionLedger.java"), yml = read("src/main/resources/application.yml");
        assertFalse(ledger.contains("${MARKETAI_LIVE_EXECUTION") || ledger.contains("${MARKETAI_ELIGIBILITY_CONFIRMED")); assertFalse(yml.contains("${MARKETAI_LIVE_EXECUTION") || yml.contains("${MARKETAI_START_MODE"));
        assertEquals(1, ledger.split("enabled=true;", -1).length - 1, "only the switch on the page"); assertTrue(yml.contains("start-mode: PAPER"));
    }
    @Test void theModeStaysPaperUntilItIsChosen() {
        var f = new TradingModeTest.Fake(); var m = new TradingMode(f, "PAPER"); assertEquals(TradingMode.Mode.PAPER, m.current()); m.maintain(); m.maintain(); assertEquals(TradingMode.Mode.PAPER, m.current()); assertFalse(f.liveOn());
        assertTrue(m.set(TradingMode.Mode.SEMI, "LIVE", true).ok(), "it can still be chosen by hand"); assertEquals(TradingMode.Mode.SEMI, m.current());
    }
}
