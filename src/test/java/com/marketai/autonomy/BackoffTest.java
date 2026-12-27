package com.marketai.autonomy;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BackoffTest {
    @Test void waitGrowsThenStopsAt120() {
        assertEquals(15L, UniverseScanner.backoffSeconds(0));
        assertEquals(30L, UniverseScanner.backoffSeconds(1));
        assertEquals(60L, UniverseScanner.backoffSeconds(2));
        assertEquals(120L, UniverseScanner.backoffSeconds(3));
        assertEquals(120L, UniverseScanner.backoffSeconds(40));
        assertEquals(15L, UniverseScanner.backoffSeconds(-2));
    }
}
