package com.marketai.controller;

import com.marketai.controller.NseOptionsController.Contract;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Whether a day is an expiry day of an index comes from the contract list itself, so a holiday that moves an expiry is right too. */
class ExpiryDaysTest {
    @Test void everyIndexHasItsOwnExpiryDays() {
        var m = NseOptionsController.expiryDays(List.of(new Contract("a", "NIFTY", "NIFTY", "CE", "2026-12-29", 1, 65, BigDecimal.ONE), new Contract("b", "NIFTY", "NIFTY", "PE", "2027-01-05", 1, 65, BigDecimal.ONE), new Contract("c", "SENSEX", "SENSEX", "CE", "2026-12-31", 1, 20, BigDecimal.ONE)));
        assertEquals(Set.of("2026-12-29", "2027-01-05"), m.get("NIFTY")); assertEquals(Set.of("2026-12-31"), m.get("SENSEX"));
        assertNull(new NseOptionsController(null, null, null).expiresOn("NIFTY", LocalDate.of(2026, 12, 29)), "nothing loaded yet: unknown, not a normal day");
    }
}
