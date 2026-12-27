package com.marketai.strategy;

import com.marketai.ai.AiTrader;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ExpiryDayTest {
    static final LocalDate TODAY = LocalDate.of(2026, 12, 22);

    static OptionPicker.Candidate c(String key, String type, LocalDate exp, double bid, double ask, double delta, long oi) {
        return new OptionPicker.Candidate(key, key, type, exp, 26000, 65, bid, ask, delta, oi);
    }

    @Test void onlyCheapCallsExpiringTodayAreChosen() {
        var all = List.of(
                c("pe", "PE", TODAY, 9.9, 10.0, -0.2, 10),
                c("nextweek", "CE", TODAY.plusDays(7), 9.9, 10.0, 0.2, 10),
                c("dear", "CE", TODAY, 49.0, 50.0, 0.5, 10),
                c("junk", "CE", TODAY, 0.9, 1.0, 0.01, 10),
                c("wide", "CE", TODAY, 5.0, 10.0, 0.3, 10),
                c("noOi", "CE", TODAY, 14.9, 15.0, 0.3, 0),
                c("far", "CE", TODAY, 5.9, 6.0, 0.1, 10),
                c("near", "CE", TODAY, 19.7, 20.0, 0.35, 10));
        var p = OptionPicker.pickExpiry(all, TODAY, 2, 20, 5);
        assertNotNull(p.chosen());
        assertEquals("near", p.chosen().key(), "the most responsive call within the cap wins");
        assertTrue(p.reasons().get("dear").contains("cap"));
        assertTrue(p.reasons().get("nextweek").contains("today"));
        assertTrue(p.reasons().get("pe").contains("Other side"));
    }

    @Test void aCallAboveTheCapIsNeverChosen() {
        var p = OptionPicker.pickExpiry(List.of(c("a", "CE", TODAY, 20.0, 20.05, 0.4, 10)), TODAY, 2, 20, 5);
        assertNull(p.chosen(), "ask 20.05 is above the INR 20 cap");
    }

    @Test void expiryDayTradesStayOutOfTheLiveGateAndRuleGuard() {
        assertTrue(AiTrader.isIdea(AiTrader.EXPIRY_PREFIX + "Bounce"));
    }
}
