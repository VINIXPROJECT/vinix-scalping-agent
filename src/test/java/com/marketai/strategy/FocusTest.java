package com.marketai.strategy;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.*;

class FocusTest {
    private static StrategyService blank() throws Exception {
        Field f = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
        f.setAccessible(true);
        var u = (sun.misc.Unsafe) f.get(null);
        return (StrategyService) u.allocateInstance(StrategyService.class); // no Spring wiring needed to test the focus rules
    }

    @Test void indicesFocusKeepsOnlyTheThreeIndices() throws Exception {
        var s = blank();
        s.setFocus("indices");
        assertEquals("indices", s.focus());
        assertTrue(s.inFocus("NSE_INDEX|Nifty 50"));
        assertTrue(s.inFocus("NSE_INDEX|Nifty Bank"));
        assertTrue(s.inFocus("BSE_INDEX|SENSEX"));
        assertFalse(s.inFocus("NSE_EQ|INE002A01018"));
        assertFalse(s.inFocus(null));
    }

    @Test void stocksFocusKeepsOnlyStocks() throws Exception {
        var s = blank();
        s.setFocus("stocks");
        assertFalse(s.inFocus("NSE_INDEX|Nifty 50"));
        assertFalse(s.inFocus("BSE_INDEX|SENSEX"));
        assertTrue(s.inFocus("NSE_EQ|INE002A01018"));
    }

    @Test void unknownFocusIsRefused() throws Exception {
        var s = blank();
        s.setFocus("indices");
        assertThrows(IllegalArgumentException.class, () -> s.setFocus("everything"), "unknown focus");
        assertEquals("indices", s.focus(), "a refused change leaves the focus as it was");
    }
}
