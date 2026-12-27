package com.marketai.autonomy;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class KeepAwakeTest {
    @Test void scriptWatchesTheAppProcessAndAsksWindowsNotToSleep() {
        String s = KeepAwake.script(4242);
        assertTrue(s.contains("Get-Process -Id 4242"));
        assertTrue(s.contains("SetThreadExecutionState(0x80000001)"));
        assertTrue(s.contains("Start-Sleep -Seconds 30"));
    }

    @Test void switchedOffDoesNothing() {
        assertEquals("switched off", new KeepAwake(false).state());
    }
}
