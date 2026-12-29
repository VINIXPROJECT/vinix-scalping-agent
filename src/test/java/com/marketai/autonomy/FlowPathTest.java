package com.marketai.autonomy;

import com.marketai.ai.ScalpAi;
import org.junit.jupiter.api.Test;

import java.nio.file.*;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** The price line repairs itself, the paper limit comes from the settings, and the research rules have no way to an order. */
class FlowPathTest {
    @Test void aSilentLineIsOpenedAgain() {
        var now = Instant.parse("2026-12-30T06:00:00Z"); var start = now.minusSeconds(600); var last = new HashMap<String, Instant>(Map.of("N", now.minusSeconds(5), "F1", now.minusSeconds(5), "F2", now.minusSeconds(120)));
        assertFalse(UniverseScanner.silent(List.of("N", "B"), last::get, start, 60, now), "one index still ticks");
        last.put("N", now.minusSeconds(70)); assertTrue(UniverseScanner.silent(List.of("N", "B"), last::get, start, 60, now)); assertFalse(UniverseScanner.silent(List.of("N", "B"), last::get, now.minusSeconds(30), 60, now), "a new line gets its time first");
        assertEquals(60L, UniverseScanner.silentSeconds(0)); assertEquals(120L, UniverseScanner.silentSeconds(1)); assertEquals(960L, UniverseScanner.silentSeconds(99)); assertFalse(UniverseScanner.silent(List.of(), last::get, start, 60, now));
    }
    @Test void theConfiguredPaperLimitIsTheOnlyOneAtTheEntry() {
        var dec = new ScalpAi.Decision(true, .8, "c1", 99, 101, 10, "x", false, null, null, false, Double.NaN, 0, null); var ids = Set.of("c1");
        assertNotNull(ScalpAi.invalid(dec, 100, 1, ids, .6), "a new signal still needs 1.2 on the index"); assertNull(ScalpAi.invalid(dec, 100, 1, ids, .6, .8)); assertNotNull(ScalpAi.invalid(dec, 100.2, 1, ids, .6, .8)); assertNotNull(ScalpAi.invalid(dec, 98, 1, ids, .6, .1), "beyond the stop is never fine");
    }
    @Test void theResearchRulesHaveNoWayToAnOrder() throws Exception {
        String src = Files.readString(Path.of("src/main/java/com/marketai/autonomy/AgentRunner.java")).replace("\r\n", "\n");
        for (String start : List.of("private void flowLook(", "private boolean flowOwn(", "private void flowAgain(", "private void flowSigns(", "private void flowTake(", "private void flowResearchLook(", "private void ownLook(", "private void rulesLook(", "private void researchLook(", "private void tradeRefused(", "private String setupGone(", "private Fill lastLook(", "private void researchTrade(", "private String testPaper(")) {
            int a = src.indexOf("    " + start), b = src.indexOf("\n    }\n", a); assertTrue(a > 0 && b > a, start); String body = src.substring(a, b);
            for (String order : List.of("paper.approve", "paper.candidate", "execution", "autoTrade", "submitBuy", "placeOrder", "executeScalp")) assertFalse(body.contains(order), start + " reaches " + order);
        }
    }
}
