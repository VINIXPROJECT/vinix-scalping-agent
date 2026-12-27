package com.marketai.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.strategy.OptionPicker;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** The AI scalper may also buy a put (paper only): decision parsing, level checks and the option list. */
class PutScalpTest {
    static final LocalDate TODAY = LocalDate.of(2026, 12, 24);
    static final Set<String> IDS = Set.of("c1", "c2");

    static ScalpAi.Decision put(double conf, double stop, double target, int ts) {
        return new ScalpAi.Decision(true, conf, "c1", stop, target, ts, "x", true);
    }

    @Test void buyPutIsParsedAsAPut() throws Exception {
        var m = new ObjectMapper();
        var p = ScalpAi.parse(m.readTree("{\"decision\":\"BUY_PUT\",\"confidence\":0.7,\"optionId\":\"c4\",\"stop\":101,\"target\":98,\"timeStopMinutes\":10,\"reason\":\"lost VWAP\"}"));
        assertTrue(p.take());
        assertTrue(p.put());
        var c = ScalpAi.parse(m.readTree("{\"decision\":\"BUY_CALL\",\"confidence\":0.7,\"optionId\":\"c1\",\"stop\":99,\"target\":102,\"timeStopMinutes\":10,\"reason\":\"r\"}"));
        assertTrue(c.take());
        assertFalse(c.put());
        var s = ScalpAi.parse(m.readTree("{\"decision\":\"SKIP\",\"confidence\":0.2,\"reason\":\"chop\"}"));
        assertFalse(s.take());
        assertFalse(s.put());
    }

    @Test void putNeedsStopAboveAndTargetBelow() {
        assertNull(ScalpAi.invalid(put(0.7, 101.0, 98.0, 10), 100, 1.0, IDS, 0.55));
        assertTrue(ScalpAi.invalid(put(0.7, 99.0, 102.0, 10), 100, 1.0, IDS, 0.55).contains("put"), "call levels are wrong for a put");
        // a call with put levels is still rejected
        var call = new ScalpAi.Decision(true, 0.7, "c1", 101.0, 98.0, 10, "x");
        assertTrue(ScalpAi.invalid(call, 100, 1.0, IDS, 0.55).contains("calls only"));
    }

    @Test void putRewardAndRiskRulesMatchCalls() {
        assertTrue(ScalpAi.invalid(put(0.7, 101.0, 99.5, 10), 100, 1.0, IDS, 0.55).contains("reward"), "0.5 reward for 1.0 risk");
        assertTrue(ScalpAi.invalid(put(0.7, 104.5, 90.0, 10), 100, 1.0, IDS, 0.55).contains("risk"), "4.5 atr of risk is too wide");
    }

    static OptionPicker.Candidate opt(String key, String type, double delta) {
        return new OptionPicker.Candidate(key, key, type, TODAY.plusDays(5), 25500, 75, 99, 100, delta, 5000);
    }

    @Test void shortlistPicksTheRequestedType() {
        var all = new ArrayList<OptionPicker.Candidate>(List.of(opt("ce1", "CE", 0.55), opt("pe1", "PE", -0.5), opt("pe2", "PE", -0.62)));
        var puts = ScalpAi.shortlist(all, TODAY, true, 3.0, 4, c -> true, "PE");
        assertEquals(2, puts.size());
        assertTrue(puts.stream().allMatch(c -> "PE".equals(c.type())));
        var calls = ScalpAi.shortlist(all, TODAY, true, 3.0, 4);
        assertEquals(1, calls.size());
        assertEquals("CE", calls.get(0).type());
    }

    @Test void theAiSeesTheOptionType() {
        var view = ScalpAi.optionsView(List.of(opt("ce1", "CE", 0.55), opt("pe1", "PE", -0.5)));
        assertEquals("CE", view.get(0).get("type"));
        assertEquals("PE", view.get(1).get("type"));
        assertEquals(0.5, (double) view.get(1).get("delta"), 1e-9, "a put's delta is shown as a positive number");
    }

    @Test void skipCodeIsKeptForSkipsAndCleanedUp() throws Exception {
        var m = new ObjectMapper();
        var a = ScalpAi.parse(m.readTree("{\"decision\":\"SKIP\",\"confidence\":0.2,\"reason\":\"chop\",\"skipCode\":\"sideways\"}"));
        assertEquals("SIDEWAYS", a.skipCode());
        var b = ScalpAi.parse(m.readTree("{\"decision\":\"SKIP\",\"confidence\":0.2,\"reason\":\"x\",\"skipCode\":\"made up\"}"));
        assertEquals("OTHER", b.skipCode());
        var c = ScalpAi.parse(m.readTree("{\"decision\":\"SKIP\",\"confidence\":0.2,\"reason\":\"x\"}"));
        assertEquals("OTHER", c.skipCode());
        var d = ScalpAi.parse(m.readTree("{\"decision\":\"BUY_PUT\",\"confidence\":0.7,\"optionId\":\"c4\",\"stop\":101,\"target\":98,\"timeStopMinutes\":10,\"reason\":\"r\",\"skipCode\":\"LATE\"}"));
        assertNull(d.skipCode(), "a taken trade has no skip code");
    }

    @Test void reclaimCallNeedsMoreConfidenceThanANormalCall() throws Exception {
        var m = new ObjectMapper();
        var r = ScalpAi.parse(m.readTree("{\"decision\":\"BUY_CALL\",\"confidence\":0.58,\"optionId\":\"c1\",\"stop\":99,\"target\":102,\"timeStopMinutes\":10,\"reason\":\"reclaim\",\"setup\":\"RECLAIM\"}"));
        assertEquals("RECLAIM", r.setup());
        assertTrue(ScalpAi.invalid(r, 100, 1.0, IDS, 0.55).contains("reclaim"), "0.58 is enough for a call but not for a reclaim");
        var ok = ScalpAi.parse(m.readTree("{\"decision\":\"BUY_CALL\",\"confidence\":0.65,\"optionId\":\"c1\",\"stop\":99,\"target\":102,\"timeStopMinutes\":10,\"reason\":\"reclaim\",\"setup\":\"RECLAIM\"}"));
        assertNull(ScalpAi.invalid(ok, 100, 1.0, IDS, 0.55));
        var plain = ScalpAi.parse(m.readTree("{\"decision\":\"BUY_CALL\",\"confidence\":0.58,\"optionId\":\"c1\",\"stop\":99,\"target\":102,\"timeStopMinutes\":10,\"reason\":\"x\"}"));
        assertNull(plain.setup());
        assertNull(ScalpAi.invalid(plain, 100, 1.0, IDS, 0.55), "a normal call is unaffected");
    }

    @Test void onlyACallCanBeAReclaim() throws Exception {
        var m = new ObjectMapper();
        var p = ScalpAi.parse(m.readTree("{\"decision\":\"BUY_PUT\",\"confidence\":0.7,\"optionId\":\"c4\",\"stop\":101,\"target\":98,\"timeStopMinutes\":10,\"reason\":\"x\",\"setup\":\"RECLAIM\"}"));
        assertNull(p.setup());
    }
}
