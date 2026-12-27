package com.marketai.strategy;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ExpiryChoiceTest {
    static final List<String> NIFTY = List.of("2026-12-29", "2026-12-22", "2027-01-05");

    @Test void theDayBeforeExpirySkipsTheOneDayOption() {
        assertEquals("2026-12-29", ExpiryChoice.choose(NIFTY, LocalDate.parse("2026-12-21"), true, 2));
    }

    @Test void onExpiryDayTheNextWeekIsUsed() {
        assertEquals("2026-12-29", ExpiryChoice.choose(NIFTY, LocalDate.parse("2026-12-22"), true, 2));
    }

    @Test void twoDaysAwayIsEnough() {
        assertEquals("2026-12-22", ExpiryChoice.choose(NIFTY, LocalDate.parse("2026-12-20"), true, 2));
    }

    @Test void minimumZeroKeepsTheOldBehaviour() {
        assertEquals("2026-12-22", ExpiryChoice.choose(NIFTY, LocalDate.parse("2026-12-21"), true, 0));
        assertEquals("2026-12-29", ExpiryChoice.choose(NIFTY, LocalDate.parse("2026-12-22"), true, 0));
    }

    @Test void whenNothingIsFarEnoughTheNearestAfterTodayIsUsed() {
        assertEquals("2026-12-22", ExpiryChoice.choose(List.of("2026-12-22"), LocalDate.parse("2026-12-21"), true, 2));
    }

    @Test void onlyTodayLeftGivesToday() {
        assertEquals("2026-12-22", ExpiryChoice.choose(List.of("2026-12-22"), LocalDate.parse("2026-12-22"), true, 2));
    }

    @Test void allowingExpiryDayKeepsTheNearest() {
        assertEquals("2026-12-22", ExpiryChoice.choose(NIFTY, LocalDate.parse("2026-12-22"), false, 2));
    }

    @Test void noExpiriesGivesNull() {
        assertNull(ExpiryChoice.choose(List.of(), LocalDate.parse("2026-12-22"), true, 2));
    }
}
