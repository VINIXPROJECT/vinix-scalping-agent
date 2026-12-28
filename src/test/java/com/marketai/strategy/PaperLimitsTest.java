package com.marketai.strategy;

import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** The limits for paper trades let one lot through, and nothing they let through counts as evidence for real money. */
class PaperLimitsTest {
    static final Instant NOW = Instant.parse("2026-12-28T06:00:00Z");
    static final OptionPicker.Candidate C = new OptionPicker.Candidate("NSE_FO|1", "NIFTY 24500 CE", "CE", LocalDate.of(2026, 12, 29), 24500, 65, 119.8, 120, 0.5, 100000);
    static OrbSetup.Signal signal(double risk) { return new OrbSetup.Signal(true, OrbSetup.Dir.CE, "t", 24500, 0, 0, 10, 24500, 24500 - risk, 24500 + 2 * risk, risk, NOW, NOW.plusSeconds(120), 0.7); }
    static TradePlanner.Plan plan(double risk, double capital, double budget) { return TradePlanner.plan(signal(risk), C, 0.05, capital, budget, 1.25, 10, 15 * 60 + 15, NOW); }

    @Test void oneLotThatIsTooBigForTheRealLimitsFitsOnPaper() {
        var real = plan(8, 5000, 250); assertFalse(real.ok()); assertTrue(real.reason().startsWith("One lot risks INR 325"), real.reason());
        var p = new PaperLimits(50000, 1500).oneLot(real, signal(8), C, 0.05, 1.25, 10, 15 * 60 + 15, NOW); assertNotNull(p); assertEquals(1, p.lots(), "never more than one lot, however much room there is"); assertEquals(65, p.quantity()); assertEquals(real.premiumStop(), p.premiumStop()); assertEquals(real.premiumTarget(), p.premiumTarget());
        assertTrue(plan(8, 5000, 1000).reason().startsWith("One lot costs INR 7800"), "the reason names the limit that really stopped it");
    }

    @Test void thePaperLimitsAreLimitsToo() {
        var real = plan(8, 5000, 250); assertNull(new PaperLimits(7000, 1500).oneLot(real, signal(8), C, 0.05, 1.25, 10, 915, NOW), "costs 7,800"); assertNull(new PaperLimits(50000, 300).oneLot(real, signal(8), C, 0.05, 1.25, 10, 915, NOW), "risks 325");
        assertNull(new PaperLimits(50000, 1500).oneLot(plan(8, 50000, 1000), signal(8), C, 0.05, 1.25, 10, 915, NOW), "a plan inside the real limits is left alone"); assertThrows(IllegalArgumentException.class, () -> new PaperLimits(0, 1500));
    }

    static StrategyConfig config(Map<String, String> set) {
        return new StrategyConfig((org.springframework.core.env.Environment) java.lang.reflect.Proxy.newProxyInstance(PaperLimitsTest.class.getClassLoader(), new Class<?>[]{org.springframework.core.env.Environment.class},
                (p, m, x) -> m.getName().equals("getProperty") ? set.getOrDefault(String.valueOf(x[0]), x.length > 1 && x[1] instanceof String d ? d : null) : null));
    }
    @Test void paperScalpsGoOnLaterAndRealOnesDoNot() {
        var c = config(Map.of()); assertEquals(885, c.scalp.latestEntryMinute()); assertEquals(920, c.scalpPaperLastEntry); assertEquals(928, c.scalpPaperClose); assertEquals(915, c.squareOffMinute, "the real square-off is untouched");
        assertTrue(c.realScalpHours(565)); assertTrue(c.realScalpHours(885)); assertFalse(c.realScalpHours(886)); assertFalse(c.realScalpHours(564));
        var wild = config(Map.of("strategy.scalp.paper-last-entry-minute", "1000", "strategy.scalp.paper-close-minute", "1000")); assertEquals(929, wild.scalpPaperClose, "never after the last price"); assertEquals(924, wild.scalpPaperLastEntry);
        assertEquals(885, config(Map.of("strategy.scalp.paper-last-entry-minute", "600")).scalpPaperLastEntry, "never shorter than the real hours");
    }

    @Test void theyAreNoEvidenceForRealMoney() {
        var l = new ArrayList<ShadowTracker.Shadow>(); for (int i = 0; i < 60; i++) { var s = new ShadowTracker.Shadow(); s.riskScale = 1; s.asTradedKnown = true; s.asTradedPnlInr = i % 3 == 0 ? -100 : 200; s.closed = NOW.minusSeconds(86400L * (i % 15)); s.paperLimit = true; l.add(s); }
        var limits = new StrategyApproval.Limits(50, 10, 1.3, 6000, 10); var none = StrategyApproval.judge(l, limits); for (var s : l) s.paperLimit = false; assertNotEquals(StrategyApproval.judge(l, limits), none, "the same trades inside the real limits do count");
        for (var s : l) s.paperLimit = true; assertEquals(StrategyApproval.judge(List.of(), limits), none);
        for (var s : l) { s.paperLimit = false; s.paperHours = true; } assertEquals(StrategyApproval.judge(List.of(), limits), none, "nor do trades bought after the real-order hours");
    }
}
