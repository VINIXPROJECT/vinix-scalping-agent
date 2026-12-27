package com.marketai.strategy;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class AiPilotTest {
    @Test void startsOffAndNeedsTheTypedWordAndAWorkingAi() {
        var p = new AiPilot(null);
        assertFalse(p.on());
        assertNotNull(p.set(true, "", true), "needs the word");
        assertNotNull(p.set(true, "pilot", true), "the word is case sensitive");
        assertNotNull(p.set(true, "PILOT", false), "needs the AI trader on and working");
        assertFalse(p.on());
        assertNull(p.set(true, " PILOT ", true));
        assertTrue(p.on());
    }

    @Test void turningOffNeverNeedsAnything() {
        var p = new AiPilot(null);
        p.set(true, "PILOT", true);
        assertNull(p.set(false, "", false));
        assertFalse(p.on());
    }

    @Test void neverActsWhileLiveOrdersAreOn() {
        var p = new AiPilot(null);
        p.set(true, "PILOT", true);
        assertTrue(p.active(false), "paper: active");
        assertFalse(p.active(true), "live orders on: the pilot goes quiet");
        assertTrue(p.on(), "but it stays switched on and resumes");
        var st = p.status(true, "2026-12-22");
        assertEquals(Boolean.TRUE, st.get("liveBlocks"));
        assertEquals(Boolean.FALSE, st.get("active"));
        assertEquals(Boolean.FALSE, p.status(false, "2026-12-22").get("liveBlocks"));
    }

    @Test void remembersThePickAndTheReportPerDay() {
        var p = new AiPilot(null);
        assertFalse(p.pickedToday("2026-12-22"));
        p.recordPick("2026-12-22", "auto", "Two underlyings have an approved rule");
        assertTrue(p.pickedToday("2026-12-22"));
        assertFalse(p.pickedToday("2026-12-23"), "a new day needs a new pick");
        assertEquals("auto", p.status(false, "2026-12-22").get("todayMode"));
        assertEquals("", p.status(false, "2026-12-23").get("todayMode"));
        assertFalse(p.reportedToday("2026-12-22"));
        p.recordReport("2026-12-22", "report text");
        assertTrue(p.reportedToday("2026-12-22"));
        assertFalse(p.reportedToday("2026-12-23"));
    }

    @Test void windowsAndWeekdays() {
        assertFalse(AiPilotRunner.pickWindow(9 * 60), "before 09:05");
        assertTrue(AiPilotRunner.pickWindow(9 * 60 + 5));
        assertTrue(AiPilotRunner.pickWindow(14 * 60 + 30));
        assertFalse(AiPilotRunner.pickWindow(14 * 60 + 31));
        assertFalse(AiPilotRunner.reportWindow(15 * 60 + 34));
        assertTrue(AiPilotRunner.reportWindow(15 * 60 + 35));
        assertFalse(AiPilotRunner.reportWindow(21 * 60 + 1));
        assertTrue(AiPilotRunner.weekday(Instant.parse("2026-12-22T05:00:00Z")), "Tuesday");
        assertFalse(AiPilotRunner.weekday(Instant.parse("2026-12-26T05:00:00Z")), "Saturday");
    }

    @Test void liveNeedsTheWordThePilotOnAndEveryGate() {
        var p = new AiPilot(null);
        assertNotNull(p.armLive("LIVE", "2026-12-23", java.util.List.of()), "pilot is off");
        p.set(true, "PILOT", true);
        assertNotNull(p.armLive("", "2026-12-23", java.util.List.of()), "needs the word");
        assertNotNull(p.armLive("live", "2026-12-23", java.util.List.of()), "the word is case sensitive");
        var err = p.armLive("LIVE", "2026-12-23", java.util.List.of("AI judge has no proven record"));
        assertNotNull(err);
        assertTrue(err.contains("AI judge has no proven record"), err);
        assertFalse(p.liveArmed("2026-12-23"), "an unmet gate never arms");
        assertNull(p.armLive(" LIVE ", "2026-12-23", java.util.List.of()));
        assertTrue(p.liveArmed("2026-12-23"));
    }

    @Test void armingLastsOneDayAndLiveWithoutItHoldsTheAi() {
        var p = new AiPilot(null);
        p.set(true, "PILOT", true);
        assertTrue(p.holdsLive(true, "2026-12-23"), "live orders on, not armed: the AI approves nothing");
        assertFalse(p.runs(true, "2026-12-23"), "no daily jobs either");
        assertFalse(p.holdsLive(false, "2026-12-23"), "paper: never held");
        assertTrue(p.runs(false, "2026-12-23"));
        p.armLive("LIVE", "2026-12-23", java.util.List.of());
        assertFalse(p.holdsLive(true, "2026-12-23"));
        assertTrue(p.runs(true, "2026-12-23"));
        assertTrue(p.holdsLive(true, "2026-12-24"), "the next day it is disarmed again");
        p.disarmLive();
        assertTrue(p.holdsLive(true, "2026-12-23"));
    }

    @Test void pilotOffNeverHoldsAnything() {
        var p = new AiPilot(null);
        assertFalse(p.holdsLive(true, "2026-12-23"), "with the pilot off, the AI trader's own live rules apply unchanged");
        assertFalse(p.runs(true, "2026-12-23"));
    }
}
