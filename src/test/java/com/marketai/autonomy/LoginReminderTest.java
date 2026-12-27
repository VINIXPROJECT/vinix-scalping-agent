package com.marketai.autonomy;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.*;

class LoginReminderTest {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static ZonedDateTime at(int day, int h, int m) { return ZonedDateTime.of(2026, 12, day, h, m, 0, 0, IST); } // 23 Dec 2026 is a Wednesday

    @Test void remindsOnAWeekdayMorningWhenNotLoggedIn() {
        assertTrue(LoginReminder.due(at(23, 9, 11), false, 0, null));
    }

    @Test void staysQuietWhenLoggedIn() {
        assertFalse(LoginReminder.due(at(23, 9, 11), true, 0, null));
    }

    @Test void staysQuietAtWeekendsAndOutsideTradingHours() {
        assertFalse(LoginReminder.due(at(26, 9, 30), false, 0, null)); // Saturday
        assertFalse(LoginReminder.due(at(27, 9, 30), false, 0, null)); // Sunday
        assertFalse(LoginReminder.due(at(23, 8, 59), false, 0, null));
        assertFalse(LoginReminder.due(at(23, 15, 16), false, 0, null));
        assertFalse(LoginReminder.due(at(23, 22, 0), false, 0, null));
    }

    @Test void waitsTenMinutesBetweenRemindersAndStopsAfterFour() {
        var t = at(23, 9, 30);
        assertFalse(LoginReminder.due(t, false, 1, t.toInstant().minusSeconds(9 * 60)));
        assertTrue(LoginReminder.due(t, false, 1, t.toInstant().minusSeconds(10 * 60)));
        assertFalse(LoginReminder.due(t, false, 4, t.toInstant().minusSeconds(3600)));
    }
}
