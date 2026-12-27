package com.marketai.strategy;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.time.LocalDate;
import static org.junit.jupiter.api.Assertions.*;

class PutPlanTest {
    @Test void aPutPlanSizesFromTheAbsoluteIndexRisk() {
        double spot = 62930, stop = 62968, target = 62890;
        var now = Instant.parse("2026-12-24T09:40:00Z");
        var sig = new OrbSetup.Signal(true, OrbSetup.Dir.PE, "AI scalp", spot, 0, 0, 20, spot, stop, target, Math.abs(spot - stop), now, now.plusSeconds(120), 0.6);
        var c = new OptionPicker.Candidate("k", "BANKNIFTY 63000 PE", "PE", LocalDate.of(2026, 12, 29), 63000, 30, 354, 355, -0.5, 9000);
        var p = TradePlanner.plan(sig, c, 0.05, 1e6, 100000, 1.0, 10, 915, now);
        assertTrue(p.ok(), p.reason());
        assertTrue(p.premiumStop() < p.entry() && p.premiumTarget() > p.entry());
        assertEquals(OrbSetup.Dir.PE, p.dir());
    }
}
