package com.marketai.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.strategy.OptionPicker;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ScalpAiTest {
    static final LocalDate TODAY = LocalDate.of(2026, 12, 17);
    static final Set<String> IDS = Set.of("c1", "c2");

    static ScalpAi.Decision d(boolean take, double conf, double stop, double target, int ts) {
        return new ScalpAi.Decision(take, conf, "c1", stop, target, ts, "x");
    }

    @Test void goodCallPasses() {
        assertNull(ScalpAi.invalid(d(true, 0.7, 99.0, 102.0, 10), 100, 1.0, IDS, 0.6));
    }

    @Test void skipAndLowConfidenceAreRejected() {
        assertEquals("skip", ScalpAi.invalid(d(false, 0.9, 99, 102, 10), 100, 1, IDS, 0.6));
        assertTrue(ScalpAi.invalid(d(true, 0.5, 99, 102, 10), 100, 1, IDS, 0.6).contains("confidence"));
    }

    @Test void putShapedAnswerIsRejected() {
        assertTrue(ScalpAi.invalid(d(true, 0.8, 101, 98, 10), 100, 1, IDS, 0.6).contains("calls only"));
    }

    @Test void rewardRiskAndRiskSizeAreChecked() {
        assertTrue(ScalpAi.invalid(d(true, 0.8, 99, 100.5, 10), 100, 1, IDS, 0.6).contains("reward"));
        assertTrue(ScalpAi.invalid(d(true, 0.8, 99.8, 101, 10), 100, 1, IDS, 0.6).contains("risk"));
        assertTrue(ScalpAi.invalid(d(true, 0.8, 95, 110, 10), 100, 1, IDS, 0.6).contains("risk"));
    }

    @Test void timeLimitAndOptionIdAreChecked() {
        assertTrue(ScalpAi.invalid(d(true, 0.8, 99, 102, 40), 100, 1, IDS, 0.6).contains("time limit"));
        var bad = new ScalpAi.Decision(true, 0.8, "c9", 99, 102, 10, "x");
        assertTrue(ScalpAi.invalid(bad, 100, 1, IDS, 0.6).contains("option id"));
    }

    @Test void missingNumbersAreRejected() {
        assertTrue(ScalpAi.invalid(d(true, 0.8, Double.NaN, 102, 10), 100, 1, IDS, 0.6).contains("missing"));
    }

    @Test void parseReadsTheSchema() throws Exception {
        var m = new ObjectMapper();
        var p = ScalpAi.parse(m.readTree("{\"decision\":\"BUY_CALL\",\"confidence\":0.72,\"optionId\":\"c2\",\"stop\":99.5,\"target\":102,\"timeStopMinutes\":12,\"reason\":\"VWAP reclaim\"}"));
        assertTrue(p.take());
        assertEquals("c2", p.optionId());
        assertEquals(12, p.timeStopMinutes());
        var s = ScalpAi.parse(m.readTree("{\"decision\":\"SKIP\",\"confidence\":0.2,\"optionId\":null,\"stop\":null,\"target\":null,\"timeStopMinutes\":null,\"reason\":\"chop\"}"));
        assertFalse(s.take());
        assertNull(ScalpAi.parse(m.readTree("{\"foo\":1}")));
        assertNull(ScalpAi.parse(null));
    }

    static OptionPicker.Candidate ce(String key, LocalDate exp, double strike, double bid, double ask, double delta, long oi) {
        return new OptionPicker.Candidate(key, "S" + key, "CE", exp, strike, 75, bid, ask, delta, oi);
    }

    @Test void shortlistKeepsNearestExpiryAndGoodQuotesOnly() {
        var all = new ArrayList<OptionPicker.Candidate>();
        all.add(ce("a", TODAY.plusDays(2), 100, 50, 50.5, 0.55, 1000));   // ok
        all.add(ce("b", TODAY.plusDays(2), 110, 40, 40.5, 0.40, 1000));   // ok, farther from 0.55
        all.add(ce("c", TODAY.plusDays(2), 120, 30, 36, 0.50, 1000));     // wide spread
        all.add(ce("d", TODAY.plusDays(2), 130, 0, 5, 0.50, 1000));       // no bid
        all.add(ce("e", TODAY.plusDays(2), 140, 20, 20.5, 0.20, 1000));   // delta too low
        all.add(ce("f", TODAY.plusDays(9), 100, 60, 60.5, 0.55, 1000));   // later expiry
        all.add(ce("g", TODAY, 100, 40, 40.5, 0.55, 1000));               // expiry day
        all.add(new OptionPicker.Candidate("p", "Sp", "PE", TODAY.plusDays(2), 100, 75, 50, 50.5, -0.55, 1000)); // put
        var l = ScalpAi.shortlist(all, TODAY, true, 3.0, 4);
        assertEquals(2, l.size());
        assertEquals("a", l.get(0).key());
        assertEquals("b", l.get(1).key());
    }

    @Test void optionsViewGivesStableIds() {
        var l = List.of(ce("a", TODAY.plusDays(2), 100, 50, 50.5, 0.55, 1000));
        var v = ScalpAi.optionsView(l);
        assertEquals("c1", v.get(0).get("id"));
        assertEquals(Math.round(50.5 * 75), v.get(0).get("costOfOneLotInr"));
    }

    @Test void cooldownAndCapsWork() {
        var s = new ScalpAi(null, true, 0.6, 3, 2, 1, 2);
        Instant t0 = TODAY.atTime(10, 0).atZone(java.time.ZoneId.of("Asia/Kolkata")).toInstant();
        assertTrue(s.mayCall("N", t0));
        s.recordCall("N", t0);
        assertFalse(s.mayCall("N", t0.plusSeconds(120)));     // inside the 3-minute cooldown
        assertTrue(s.mayCall("N", t0.plusSeconds(200)));
        assertTrue(s.mayCall("B", t0.plusSeconds(10)));       // another index is not on cooldown
        s.recordCall("B", t0.plusSeconds(10));
        assertFalse(s.mayCall("S", t0.plusSeconds(500)));     // day cap of 2 reached
        assertTrue(s.mayTake("N", t0));
        s.recordTake("N", t0);
        assertFalse(s.mayTake("N", t0));                      // one trade per index per day here
        assertFalse(s.mayCall("N", t0.plusSeconds(86400 * 0 + 600)));
        assertTrue(s.mayCall("N", t0.plusSeconds(86400)));    // next day resets
    }

    @Test void disabledNeverCalls() {
        var s = new ScalpAi(null, false, 0.6, 3, 60, 4, 2);
        assertFalse(s.mayCall("N", Instant.now()));
        assertEquals("", s.line());
    }

    @Test void extraTestFiltersAndExtrasAreAdded() {
        var all = new ArrayList<OptionPicker.Candidate>();
        all.add(ce("a", TODAY.plusDays(2), 100, 50, 50.5, 0.55, 1000));
        all.add(ce("b", TODAY.plusDays(2), 110, 40, 40.5, 0.45, 1000));
        var l = ScalpAi.shortlist(all, TODAY, true, 3.0, 4, c -> !c.key().equals("a"));
        assertEquals(1, l.size());
        assertEquals("b", l.get(0).key());
        var v = ScalpAi.optionsView(l, c -> java.util.Map.of("volumeToday", 5000L));
        assertEquals(5000L, v.get(0).get("volumeToday"));
        assertEquals("c1", v.get(0).get("id"));
    }

    @Test void minimumVolumeIsConfigurable() {
        assertEquals(1000L, new ScalpAi(null).minOptionVolume());
        assertEquals(1000L, new ScalpAi(null, true, 0.6, 3, 60, 4, 2).minOptionVolume());
        assertEquals(250L, new ScalpAi(null, true, 0.6, 3, 60, 4, 2, 250).minOptionVolume());
    }
}
