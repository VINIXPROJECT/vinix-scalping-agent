package com.marketai.autonomy;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RotationTest {
    @Test void fasterMarketsRotateFaster() {
        assertEquals(20L, UniverseScanner.rotationSeconds(0.45));
        assertEquals(30L, UniverseScanner.rotationSeconds(0.20));
        assertEquals(60L, UniverseScanner.rotationSeconds(0.08));
        assertEquals(120L, UniverseScanner.rotationSeconds(0.01));
        assertEquals(20L, UniverseScanner.rotationSeconds(0.30));
    }

    @Test void changeOverNeedsEnoughSamples() {
        var h = new ArrayList<Double>();
        for (int i = 0; i < 11; i++) h.add(100.0);
        assertEquals(0.0, UniverseScanner.changeOver(h, 12));
        h.add(100.5);
        assertEquals(0.5, UniverseScanner.changeOver(h, 12), 1e-9);
        assertEquals(0.0, UniverseScanner.changeOver(List.of(), 12));
    }

    @Test void downMovesAreNegative() {
        var h = new ArrayList<Double>();
        for (int i = 0; i < 12; i++) h.add(200.0 - i * 0.1);
        assertTrue(UniverseScanner.changeOver(h, 12) < 0);
    }
}
