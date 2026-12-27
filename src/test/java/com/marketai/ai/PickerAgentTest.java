package com.marketai.ai;

import com.marketai.strategy.ShadowTracker.Shadow;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class PickerAgentTest {
    static final Instant T0 = Instant.parse("2026-12-21T04:00:00Z");

    static PickerAgent.Chosen ch(String key, int rank, String lean) { return new PickerAgent.Chosen(key, key.toUpperCase(), rank, lean, "test"); }

    static PickerAgent.Run run(long min, PickerAgent.Chosen... picks) { return new PickerAgent.Run(T0.plusSeconds(60 * min), List.of(picks), 18); }

    static Shadow trade(String key, String dir, long min, double r) {
        var s = new Shadow();
        s.underlyingKey = key; s.direction = dir; s.created = T0.plusSeconds(60 * min); s.r = r; s.status = "CLOSED";
        return s;
    }

    static PickerAgent.Group group(PickerAgent.Outcomes o, String start) {
        return o.groups().stream().filter(g -> g.name().startsWith(start)).findFirst().orElseThrow();
    }

    @Test void cleanDropsUnknownBannedRepeatedAndDirectionlessPicks() {
        var keys = Map.of("RELIANCE", "k1", "TCS", "k2", "INFY", "k3", "SBIN", "k4");
        var raw = List.of(new AiTrader.Pick("tcs", 2, "DOWN", "b"), new AiTrader.Pick("RELIANCE", 1, "UP", "a"),
                new AiTrader.Pick("UNKNOWN", 3, "UP", "x"), new AiTrader.Pick("INFY", 4, "UP", "banned"),
                new AiTrader.Pick("TCS", 5, "UP", "repeat"), new AiTrader.Pick("SBIN", 6, "NEUTRAL", "no direction"));
        var out = PickerAgent.clean(raw, keys, Set.of("INFY"));
        assertEquals(2, out.size());
        assertEquals("RELIANCE", out.get(0).symbol());
        assertEquals(1, out.get(0).rank());
        assertEquals("TCS", out.get(1).symbol());
        assertEquals(2, out.get(1).rank());
    }

    @Test void cleanKeepsAtMostFivePicks() {
        var keys = new java.util.HashMap<String, String>();
        var raw = new ArrayList<AiTrader.Pick>();
        for (int i = 0; i < 8; i++) { keys.put("S" + i, "k" + i); raw.add(new AiTrader.Pick("S" + i, i + 1, "UP", "")); }
        assertEquals(PickerAgent.TOP, PickerAgent.clean(raw, keys, Set.of()).size());
    }

    @Test void signalIsMatchedToTheListThatWasCurrentWhenItAppeared() {
        var runs = List.of(run(0, ch("a", 1, "UP")), run(60, ch("b", 1, "DOWN")));
        var o = PickerAgent.outcomes(runs, List.of(trade("a", "CE", 30, 1.0), trade("a", "CE", 90, -1.0), trade("b", "PE", 100, 2.0)));
        assertEquals(2, group(o, "Picked, in").count(), "a at 30 min and b at 100 min");
        assertEquals(1, group(o, "Not picked").count(), "a at 90 min: the newer list does not have it");
        assertEquals(3, o.matched());
    }

    @Test void pickedAgainstTheLeanAndNoListAreSeparate() {
        var runs = List.of(run(0, ch("a", 1, "UP")));
        var o = PickerAgent.outcomes(runs, List.of(trade("a", "PE", 10, -1.0), trade("a", "CE", 400, 1.0)));
        assertEquals(1, group(o, "Picked, against").count());
        assertEquals(1, group(o, "No list").count(), "a list older than 2 hours does not count");
        assertEquals(1, o.unmatched());
    }

    @Test void readingWaitsForEnoughEvidence() {
        var o = PickerAgent.outcomes(List.of(run(0, ch("a", 1, "UP"))), List.of(trade("a", "CE", 5, 1.0)));
        assertTrue(o.reading().startsWith("Collecting data"));
    }

    @Test void readingComparesPickedWithTheOthers() {
        var runs = List.of(run(0, ch("a", 1, "UP")));
        var good = new ArrayList<Shadow>();
        for (int i = 0; i < 25; i++) { good.add(trade("a", "CE", 5, i % 2 == 0 ? 1.0 : 0.5)); good.add(trade("z", "CE", 5, i % 2 == 0 ? -1.0 : 0.2)); }
        assertTrue(PickerAgent.outcomes(runs, good).reading().contains("did better"));
        var bad = new ArrayList<Shadow>();
        for (int i = 0; i < 25; i++) { bad.add(trade("a", "CE", 5, -1.0)); bad.add(trade("z", "CE", 5, 1.0)); }
        assertTrue(PickerAgent.outcomes(runs, bad).reading().contains("did not do better"));
    }

    @Test void laterListWinsOnATie() {
        var r = PickerAgent.runAt(List.of(run(0, ch("a", 1, "UP")), run(0, ch("b", 1, "UP"))), T0.plusSeconds(60));
        assertEquals("b", r.picks().get(0).key());
    }
}
