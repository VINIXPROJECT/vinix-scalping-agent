package com.marketai.strategy;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** The stop / keep / wait report, the option ranking and the volatility history. */
class PerformanceReportTest {
    static ShadowTracker.Shadow t(int day, int utcHour, double net, String trigger) {
        var s = new ShadowTracker.Shadow();
        s.status = "CLOSED"; s.strategy = "Range scalp"; s.direction = "CE"; s.underlyingSymbol = "NIFTY"; s.quantity = 75; s.entry = 100; s.premiumStop = 80;
        s.underlyingEntry = 25000; s.underlyingStop = 24980; s.underlyingTarget = 25030;
        s.created = Instant.parse("2026-12-01T00:00:00Z").plusSeconds(day * 86400L + utcHour * 3600L); s.closed = s.created.plusSeconds(600);
        s.asTradedKnown = true; s.asTradedPnlInr = net; s.asTradedExit = 100 + (net + 66) / 75; s.r = net > 0 ? 1 : -1; s.triggers = List.of(trigger);
        return s;
    }
    static List<ShadowTracker.Shadow> many(int n, int hour, double net, String trigger) { var l = new ArrayList<ShadowTracker.Shadow>(); for (int i = 0; i < n; i++) l.add(t(i, hour, net, trigger)); return l; }
    static Map<String, Object> only(List<ShadowTracker.Shadow> l) { var r = PerformanceReport.build(l, "v"); assertEquals(1, r.size()); return r.get(0); }
    @SuppressWarnings("unchecked") static String said(Map<String, Object> m) { return String.join(" ", (List<String>) m.get("findings")); }

    @Test void aSmallSampleGetsNoVerdict() { assertEquals("MORE", only(many(19, 5, -500, "x")).get("state")); }

    @Test void aClearLoserShouldStopAndTheReportSaysWhere() {
        var l = many(10, 4, 300, "bounce"); l.addAll(many(15, 7, -500, "broke the 10-minute high")); // 09:30 wins, 12:30 loses (IST)
        var m = only(l);
        assertEquals("STOP", m.get("state"));
        assertTrue(said(m).contains("Weakest hour: 12:00 to 13:00, 15 trades lost ₹7,500"), said(m));
        assertTrue(said(m).contains("Weakest trigger: \"broke the 10-minute high\""), said(m));
        assertFalse(said(m).contains("bounce"));
    }

    @Test void profitNeedsFiftyTradesToCountAsWorking() {
        assertEquals("KEEP", only(many(30, 5, 200, "x")).get("state"));
        assertEquals("WORKING", only(many(50, 5, 200, "x")).get("state"));
    }

    @Test void chargesAndTheOptionAreBlamedWhenTheyAreTheReason() {
        var l = many(25, 5, -30, "x"); l.forEach(s -> s.r = 0.3);
        var m = only(l);
        assertEquals(25 * 66.0, (double) m.get("chargesInr"), 1e-6); assertTrue((double) m.get("grossInr") > 0);
        assertTrue(said(m).contains("Charges turn a gain of ₹900 into a loss of ₹750"), said(m));
        assertTrue(said(m).contains("25 of 25 trades were right about the index but still lost money"), said(m));
    }

    @Test void stopsThatAreTooTightOrTooWideAreNoticed() {
        var tight = many(20, 5, -400, "x"); for (int i = 0; i < 20; i++) { tight.get(i).afterStopSeen = true; tight.get(i).rightAfterStop = i % 2 == 0; }
        assertTrue(said(only(tight)).contains("Stops may be too tight: 10 of 20"), said(only(tight)));
        var wide = many(20, 5, 400, "x"); wide.forEach(s -> s.worstUnderlying = 24996); // used a fifth of the stop
        assertTrue(said(only(wide)).contains("wider than needed"));
        assertEquals(0.2, ShadowTracker.worstShare(wide.get(0)), 1e-9);
    }

    static OptionPicker.Candidate c(String key, double strike, double bid, double ask, double delta) { return new OptionPicker.Candidate(key, key, "CE", LocalDate.of(2026, 12, 29), strike, 75, bid, ask, delta, 90000); }

    @Test void optionsAreRankedByWhatTheyCostAgainstTheMove() {
        var tight = c("tight", 25000, 119.9, 120, 0.5); var wideSpread = c("wide", 25000, 117, 120, 0.5); var cheap = c("cheap", 25200, 49.9, 50, 0.36);
        var fastDecay = new OptionRank.Greeks(-75, 0, 0); // 0.2 a minute
        var r = OptionRank.rank(List.of(wideSpread, cheap, tight), k -> null, 8, 0, 3);
        assertEquals(List.of("tight", "cheap", "wide"), r.stream().map(x -> x.c().key()).toList());
        assertTrue(OptionRank.rate(tight, fastDecay, 8, 0).costShare() > OptionRank.rate(tight, null, 8, 0).costShare(), "time decay costs");
        assertEquals(0.2, OptionRank.rate(tight, fastDecay, 8, 0).thetaPerMinute(), 1e-9);
        assertNull(OptionRank.rate(tight, null, 8, 0).thetaPerMinute(), "unknown is not zero");
        assertEquals("cheap", OptionRank.rank(List.of(tight, cheap), k -> null, 8, 400, 2).get(0).c().key(), "one lot of the other risks more than the budget");
    }

    @Test void volatilityIsOnlyComparedAfterTwentyDays() {
        var h = new IvHistory(null); var d = LocalDate.of(2026, 1, 1);
        for (int i = 0; i < 19; i++) h.record("N", d.plusDays(i), 10 + i, Instant.now());
        assertNull(h.percentile("N", d.plusDays(30), 15));
        h.record("N", d.plusDays(19), 29, Instant.now());
        assertEquals(50.0, h.percentile("N", d.plusDays(30), 20), 1e-9); // 10..19 are lower
        h.record("N", d.plusDays(20), 0, Instant.now()); assertEquals(20, h.days("N"), "a missing value is not stored");
    }
}
