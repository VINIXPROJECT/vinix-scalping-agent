package com.marketai.strategy;

import com.marketai.audit.Candles;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SpreadPlannerTest {
    static final LocalDate TODAY = LocalDate.of(2026, 12, 17);
    static final Instant NOW = ZonedDateTime.of(TODAY.atTime(9, 36), Candles.IST).toInstant();

    /** NIFTY chain around 26020, strikes every 50, one weekly expiry; mid price falls ~25 per 50 points for calls. */
    static List<OptionPicker.Candidate> chain(LocalDate expiry) {
        var out = new ArrayList<OptionPicker.Candidate>();
        for (int k = 25700; k <= 26350; k += 50) {
            double dist = (k - 26020) / 50.0;
            double callDelta = Math.max(0.03, Math.min(0.97, 0.5 - dist * 0.08)), putDelta = callDelta - 1;
            double call = Math.max(2, 140 - dist * 24), put = Math.max(2, 120 + dist * 24);
            double hc = Math.max(0.05, call * 0.002), hp = Math.max(0.05, put * 0.002); // half-spread scales with price, as on NIFTY weeklies
            out.add(new OptionPicker.Candidate("CE" + k, "NIFTY " + k + " CE", "CE", expiry, k, 75, call - hc, call + hc, callDelta, 1000));
            out.add(new OptionPicker.Candidate("PE" + k, "NIFTY " + k + " PE", "PE", expiry, k, 75, put - hp, put + hp, putDelta, 1000));
        }
        return out;
    }

    static OrbSetup.Signal bullish() {
        return new OrbSetup.Signal(true, OrbSetup.Dir.CE, "Breakout", 26020, 26000, 25950, 30, 26020, 26000, 26060, 20, NOW, NOW.plusSeconds(600), 0.6);
    }

    @Test void bullCallSpreadBuysNearHalfDeltaAndSellsNearTheTarget() {
        var p = SpreadPlanner.plan(SpreadPlanner.Kind.DEBIT, bullish(), chain(TODAY.plusDays(7)), TODAY, true, SpreadPlanner.Params.defaults(), 5000, 60, 915, NOW);
        assertTrue(p.ok(), p.reason());
        assertEquals("Bull call spread", p.name());
        assertEquals(26000.0, p.buy().strike(), 1e-9);
        assertEquals(26050.0, p.sell().strike(), 1e-9);
        assertEquals(p.buy().price() - p.sell().price(), p.net(), 1e-9);
        assertEquals(50 - p.net(), p.maxProfit(), 1e-9);
        assertEquals(p.net(), p.maxLoss(), 1e-9);
        assertEquals(26000 + p.net(), p.breakeven(), 1e-9);
        assertEquals((int) Math.floor(5000 / (p.maxLoss() * 75)) * 75, p.quantity());
    }

    @Test void bullPutSpreadSellsAboutThirtyDeltaBelowAndHedgesTwoStrikesLower() {
        var p = SpreadPlanner.plan(SpreadPlanner.Kind.CREDIT, bullish(), chain(TODAY.plusDays(7)), TODAY, true, SpreadPlanner.Params.defaults(), 5000, 60, 915, NOW);
        assertTrue(p.ok(), p.reason());
        assertEquals("Bull put spread", p.name());
        assertTrue(p.sell().strike() < 26020 && Math.abs(Math.abs(p.sell().delta()) - 0.30) <= 0.05, "short put " + p.sell());
        assertEquals(p.sell().strike() - 100, p.buy().strike(), 1e-9);
        assertEquals(p.sell().price() - p.buy().price(), p.net(), 1e-9);
        assertEquals(100 - p.net(), p.maxLoss(), 1e-9);
        assertEquals(p.sell().strike() - p.net(), p.breakeven(), 1e-9);
    }

    @Test void refusesExpiryDayAndTooLittleRisk() {
        var none = SpreadPlanner.plan(SpreadPlanner.Kind.DEBIT, bullish(), chain(TODAY), TODAY, true, SpreadPlanner.Params.defaults(), 5000, 60, 915, NOW);
        assertFalse(none.ok());
        assertTrue(none.reason().startsWith("No usable expiry"), none.reason());
        var poor = SpreadPlanner.plan(SpreadPlanner.Kind.DEBIT, bullish(), chain(TODAY.plusDays(7)), TODAY, true, SpreadPlanner.Params.defaults(), 100, 60, 915, NOW);
        assertFalse(poor.ok());
        assertTrue(poor.reason().startsWith("One lot can lose INR"), poor.reason());
    }
}
