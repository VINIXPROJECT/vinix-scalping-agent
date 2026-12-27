package com.marketai.strategy;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AutoTradeTest {
    @Test void startsOffAndNeedsTheTypedWordToTurnOn() {
        var a = new AutoTrade(null);
        assertFalse(a.on());
        assertNotNull(a.set(true, ""));
        assertNotNull(a.set(true, "auto"));
        assertNotNull(a.set(true, null));
        assertFalse(a.on());
        assertNull(a.set(true, " AUTO "));
        assertTrue(a.on());
    }

    @Test void turningOffNeverNeedsAWord() {
        var a = new AutoTrade(null);
        a.set(true, "AUTO");
        assertNull(a.set(false, ""));
        assertFalse(a.on());
    }

    @Test void countsOrdersPerDay() {
        var a = new AutoTrade(null);
        a.placed("NIFTY 26000 CE x 75", "2026-12-22");
        a.placed("SBIN 800 CE x 750", "2026-12-22");
        assertEquals(2, a.status("2026-12-22").get("placedToday"));
        assertEquals(0, a.status("2026-12-23").get("placedToday"), "a new day starts at zero");
        a.placed("X", "2026-12-23");
        assertEquals(1, a.status("2026-12-23").get("placedToday"));
    }
}
