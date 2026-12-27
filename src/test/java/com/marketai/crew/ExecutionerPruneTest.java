package com.marketai.crew;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ExecutionerPruneTest {
    @Test void forgetsClosedTradesAndKeepsOpenOnes() {
        var best = new HashMap<String, Double>();
        best.put("a", 100.0); best.put("b", 200.0); best.put("c", 300.0);
        Executioner.prune(best, List.of("b"));
        assertEquals(1, best.size());
        assertEquals(200.0, best.get("b"), 1e-9);
    }

    @Test void noOpenTradesEmptiesTheMemory() {
        var best = new HashMap<String, Double>();
        best.put("a", 1.0);
        Executioner.prune(best, List.of());
        assertTrue(best.isEmpty());
    }
}
