package com.marketai.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class LessonParseTest {
    @Test void onlyAskedTradesWithTextAreKeptAndTextIsShortened() throws Exception {
        var r = new ObjectMapper().readTree("{\"lessons\":[{\"id\":\"a\",\"lesson\":\"Fell at once after the open.\"},{\"id\":\"zzz\",\"lesson\":\"not asked\"},{\"id\":\"b\",\"lesson\":\"\"},{\"id\":\"c\",\"lesson\":\"" + "x".repeat(400) + "\"}]}");
        var out = AiTrader.parseLessons(r, Set.of("a", "b", "c"));
        assertEquals(2, out.size());
        assertEquals("a", out.get(0).id());
        assertEquals(220, out.get(1).lesson().length());
        assertTrue(AiTrader.parseLessons(null, Set.of("a")).isEmpty());
    }
}
