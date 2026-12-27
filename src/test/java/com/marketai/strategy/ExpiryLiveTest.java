package com.marketai.strategy;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ExpiryLiveTest {
    static final String DAY = "2026-12-22";

    @Test void needsTheWordLiveLiveOrdersOnAndANotPausedDay() {
        var x = new ExpiryLive();
        assertNotNull(x.arm("live", DAY, true, false));
        assertNotNull(x.arm("LIVE", DAY, false, false), "live orders switch must be on");
        assertNotNull(x.arm("LIVE", DAY, true, true), "not while paused");
        assertFalse(x.armed(DAY));
        assertNull(x.arm("LIVE", DAY, true, false));
        assertTrue(x.armed(DAY));
        assertFalse(x.armed("2026-12-23"), "armed for one day only");
        x.disarm();
        assertFalse(x.armed(DAY));
    }

    @Test void twoTradesThenStopAndStopAfterALoss() {
        var x = new ExpiryLive();
        assertEquals("not armed", x.blocker(DAY, true, false, false));
        x.arm("LIVE", DAY, true, false);
        assertNull(x.blocker(DAY, true, false, false));
        assertEquals("live orders are off", x.blocker(DAY, false, false, false));
        assertEquals("paused for today", x.blocker(DAY, true, true, false));
        assertEquals("stopped after a loss today", x.blocker(DAY, true, false, true));
        x.placed(DAY);
        assertNull(x.blocker(DAY, true, false, false));
        x.placed(DAY);
        assertNotNull(x.blocker(DAY, true, false, false), "two trades is the limit");
        assertEquals(0, x.tradesToday("2026-12-23"));
    }

    @Test void onlyALosingLiveExpiryTradeFromTodayStopsTheDay() {
        var today = LocalDate.of(2026, 12, 22);
        var loss = shadow("Expiry live: x", "CLOSED", -1.0, Instant.parse("2026-12-22T05:00:00Z"));
        var win = shadow("Expiry live: x", "CLOSED", 1.0, Instant.parse("2026-12-22T05:00:00Z"));
        var paperLoss = shadow("Expiry day: x", "CLOSED", -1.0, Instant.parse("2026-12-22T05:00:00Z"));
        var oldLoss = shadow("Expiry live: x", "CLOSED", -1.0, Instant.parse("2026-12-15T05:00:00Z"));
        var open = shadow("Expiry live: x", "OPEN", -1.0, Instant.parse("2026-12-22T05:00:00Z"));
        assertTrue(ExpiryLive.lostToday(List.of(loss), "Expiry live: ", today));
        assertFalse(ExpiryLive.lostToday(List.of(win, paperLoss, oldLoss, open), "Expiry live: ", today));
    }

    static ShadowTracker.Shadow shadow(String strategy, String status, double r, Instant created) {
        var s = new ShadowTracker.Shadow();
        s.strategy = strategy; s.status = status; s.r = r; s.created = created;
        return s;
    }
}
