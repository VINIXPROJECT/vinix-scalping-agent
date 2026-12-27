package com.marketai.audit;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

class NseTextTest {
    @Test void parsesNseDates() {
        assertEquals(LocalDate.of(2026, 12, 19), NseText.date("19-Dec-2026"));
        assertEquals(LocalDate.of(2026, 12, 19), NseText.date("19-DEC-2026 18:30:00"));
        assertEquals(LocalDate.of(2027, 1, 26), NseText.date("26-Jan-2027"));
        assertEquals(LocalDate.of(2026, 12, 19), NseText.date("2026-12-19"));
        assertNull(NseText.date("tomorrow"), "unparseable date");
    }

    @Test void detectsStatutoryAuditorEvents() {
        assertEquals("RESIGNED", NseText.auditorEvent("Resignation of Statutory Auditors"));
        assertEquals("RESIGNED", NseText.auditorEvent("Intimation that the Statutory Auditor has tendered resignation"));
        assertEquals("CHANGED", NseText.auditorEvent("Appointment of M/s ABC & Co as Statutory Auditors"));
        assertEquals("CHANGED", NseText.auditorEvent("Change in Auditors"));
        assertEquals("", NseText.auditorEvent("Appointment of Secretarial Auditor"));
        assertEquals("", NseText.auditorEvent("Resignation of Internal Auditor"));
        assertEquals("", NseText.auditorEvent("Outcome of Board Meeting - dividend"));
    }

    @Test void recognisesResultsMeetingsAndNumbers() {
        assertTrue(NseText.isResults("Financial Results"), "results");
        assertTrue(NseText.isResults("To consider and approve the Unaudited Financial Results for the quarter"), "unaudited");
        assertFalse(NseText.isResults("Fund Raising"), "fund raising");
        assertEquals(1234.5, NseText.number("1,234.50"), 1e-9);
        assertEquals(12.5, NseText.number("12.5%"), 1e-9);
        assertNull(NseText.number("-"), "dash is not a number");
        assertEquals("a;b c", NseText.clean("a,b\nc"));
    }
}
