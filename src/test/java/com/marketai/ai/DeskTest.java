package com.marketai.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DeskTest {
    static Desk parse(String manager, String newsRisk) throws Exception {
        String json = """
                {"bull":{"case":"Breakout with volume","strength":0.7},"bear":{"case":"Late in the day","strength":0.4},
                 "market":{"view":"bullish","note":"Trend up"},"news":{"tone":"NEUTRAL","risk":"%s","note":"Nothing special"},
                 "manager":%s}""".formatted(newsRisk, manager);
        return Desk.parse(new ObjectMapper().readTree(json));
    }

    static AiTrader.Judgement take(double size) { return new AiTrader.Judgement(true, 0.7, size, 100.0, 130.0, "Rule and trend agree", 115.0, 130.0); }

    @Test void proceedLeavesTheJudgementAlone() throws Exception {
        var d = parse("{\"decision\":\"PROCEED\",\"sizeFraction\":1,\"reason\":\"fine\"}", "NONE");
        var j = take(0.75);
        assertTrue(j == d.applyTo(j));
        assertEquals("BULLISH", d.market().view());
    }

    @Test void skipTurnsATakeIntoASkipWithTheReason() throws Exception {
        var d = parse("{\"decision\":\"SKIP\",\"sizeFraction\":1,\"reason\":\"bear case wins\"}", "NONE");
        var out = d.applyTo(take(1));
        assertFalse(out.take());
        assertTrue(out.reason().startsWith("Desk: bear case wins"));
    }

    @Test void shrinkNeverRaisesTheSize() throws Exception {
        var d = parse("{\"decision\":\"SHRINK\",\"sizeFraction\":0.75,\"reason\":\"thin\"}", "NONE");
        assertEquals(0.5, d.applyTo(take(0.5)).sizeFraction(), 1e-9, "judge already smaller: stays smaller");
        assertEquals(0.75, d.applyTo(take(1)).sizeFraction(), 1e-9);
        assertEquals(100.0, d.applyTo(take(1)).stop(), "stop untouched");
    }

    @Test void aMajorNewsRiskCutsTheSizeToHalfEvenIfTheManagerSaidProceed() throws Exception {
        var d = parse("{\"decision\":\"PROCEED\",\"sizeFraction\":1,\"reason\":\"fine\"}", "MAJOR");
        assertEquals("SHRINK", d.manager().decision());
        assertEquals(0.5, d.applyTo(take(1)).sizeFraction(), 1e-9);
    }

    @Test void aSkippedJudgementStaysSkippedAndANullStaysNull() throws Exception {
        var d = parse("{\"decision\":\"PROCEED\",\"sizeFraction\":1,\"reason\":\"fine\"}", "NONE");
        var skip = new AiTrader.Judgement(false, 0.2, 1, null, null, "no", null, null);
        assertTrue(skip == d.applyTo(skip));
        assertNull(d.applyTo(null));
    }

    @Test void anUnknownDecisionOrMissingManagerGivesNoDesk() throws Exception {
        assertNull(parse("{\"decision\":\"BUY MORE\",\"sizeFraction\":3,\"reason\":\"x\"}", "NONE"));
        assertNull(Desk.parse(new ObjectMapper().readTree("{\"bull\":{\"case\":\"x\"}}")));
        assertNull(Desk.parse(null));
    }

    @Test void oddValuesAreCleaned() throws Exception {
        var d = parse("{\"decision\":\"shrink\",\"sizeFraction\":9,\"reason\":\"" + "x".repeat(500) + "\"}", "huge");
        assertEquals("NONE", d.news().risk());
        assertEquals(1.0, d.manager().sizeFraction(), 1e-9);
        assertTrue(d.manager().reason().length() <= 300);
    }
}
