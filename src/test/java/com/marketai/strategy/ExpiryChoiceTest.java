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

    @Test void thisWeeksOptionIsUsedUntilTheDayBefore() {
        var sensex = List.of("2026-12-31", "2027-01-07", "2027-01-14");
        assertEquals("2026-12-31", ExpiryChoice.choose(sensex, LocalDate.parse("2026-12-30"), true, 1)); assertEquals("2027-01-07", ExpiryChoice.choose(sensex, LocalDate.parse("2026-12-31"), true, 1), "never on the expiry day itself");
        assertEquals("2027-01-05", ExpiryChoice.choose(List.of("2027-01-05", "2027-01-12"), LocalDate.parse("2026-12-30"), true, 1));
    }
    @Test void anIndexWithMonthlyOptionsOnlyIsNotWeekly() {
        var day = LocalDate.parse("2026-12-30");
        assertTrue(ExpiryChoice.weekly(List.of("2027-01-05", "2027-01-12", "2027-01-19"), day)); assertTrue(ExpiryChoice.weekly(List.of("2027-01-12", "2027-01-04"), day), "a holiday moved one"); assertFalse(ExpiryChoice.weekly(List.of("2027-01-25"), day)); assertFalse(ExpiryChoice.weekly(List.of("2027-01-25", "2027-02-23"), day)); assertFalse(ExpiryChoice.weekly(List.of("2026-12-29", "2027-01-05"), day), "what has expired does not count");
    }
    @Test void bankNiftyIsScalpedWithItsMonthlyOption() throws Exception {
        assertEquals("2027-01-25", ExpiryChoice.choose(List.of("2027-01-25", "2027-02-23"), LocalDate.parse("2026-12-30"), true, 1));
        assertTrue(java.nio.file.Files.readString(java.nio.file.Path.of("src/main/resources/application.yml")).contains("weekly-only: ${SCALP_WEEKLY_ONLY:false}"), "it is not left out");
    }
}
