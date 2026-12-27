package com.marketai.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class InvestAiTest {
    @Test void buyNeedsEnoughConfidence() throws Exception {
        var n = new ObjectMapper().readTree("{\"verdict\":\"buy\",\"confidence\":72,\"thesis\":\"Growing profit.\",\"risks\":[\"a\",\"b\",\"c\",\"d\"],\"fundamentals\":\"ok\",\"longTarget\":120,\"horizon\":\"12-24 months\"}");
        var v = InvestAi.parse(n, true);
        assertEquals("BUY", v.verdict());
        assertTrue(v.buy(70) && !v.buy(75));
        assertEquals(3, v.risks().size());
    }

    @Test void unknownVerdictIsAvoidAndMissingFieldsAreSafe() throws Exception {
        var v = InvestAi.parse(new ObjectMapper().readTree("{\"verdict\":\"STRONG BUY!!\"}"), false);
        assertEquals("AVOID", v.verdict());
        assertFalse(v.buy(0));
        assertEquals(0, v.longTarget(), 0.0001);
    }

    @Test void jsonIsFoundInsideProse() {
        assertEquals("{\"a\":1}", InvestAi.jsonObject("Here you go: {\"a\":1} thanks"));
        assertNull(InvestAi.jsonObject("no json here"));
    }
}
