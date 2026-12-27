package com.marketai.strategy;

import org.junit.jupiter.api.Test;

import com.marketai.phase4.Telegram;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RuleGuardTest {
    static String v(Double... rs) { return RuleGuard.verdict(List.of(rs), 4, 8, 5, -2.5); }

    @Test void healthyRuleStaysOn() {
        assertNull(v());
        assertNull(v(-1.0, -1.0, 1.5));
        assertNull(v(-1.0, -1.0, -1.0, 1.5, 1.5), "a win breaks the losing run");
        assertNotNull(v(-1.0, -1.0, -1.0, 1.5, -1.0), "...but five signals totalling -3.5R is still switched off");
        assertNull(v(1.5, -1.0, 1.5, -1.0, 1.5, -1.0, 1.5), "mixed results around break-even");
    }

    @Test void fourLossesInARowSwitchesOff() {
        assertNotNull(v(-1.0, -1.0, -1.0, -1.0));
        assertTrue(v(1.5, 1.5, -1.0, -0.6, -1.0, -0.2).contains("4 signals in a row"));
        assertNull(v(-1.0, -1.0, -1.0), "three is not enough");
        assertNull(v(-1.0, -1.0, -1.0, 0.0), "a flat trade is not a loss, so the run is broken");
    }

    @Test void badStretchOverEightSignalsSwitchesOff() {
        // 2 wins and 4 losses interleaved: no 4-run, but the total is -2.5R or worse
        assertNotNull(v(-1.0, 1.0, -1.0, -1.0, 0.5, -1.0, -1.0));
        String why = v(-1.0, 1.0, -1.0, -1.0, 0.5, -1.0, -1.0);
        assertTrue(why.contains("add up to"), why);
        assertNotNull(v(-1.0, 1.0, -1.0, -1.0, 0.5, -1.0), "exactly -2.5R counts");
        assertNull(v(-1.0, 1.0, -1.0, -1.0, 0.5, -0.9), "-2.4R is still fine");
        assertNull(v(-1.0, -1.0, -1.0, 1.0), "only 4 signals: too few for the total test");
    }

    @Test void windowOnlyLooksAtTheLastEight() {
        // old heavy losses are outside the last eight signals
        assertNull(RuleGuard.verdict(List.of(-1.0, 1.0, -1.0, 1.0, 2.0, 2.0, 1.0, 1.0, 1.0, 1.0, -0.5), 4, 8, 5, -2.5));
    }

    /** A rule that is approved now, with results and finder time we can change. */
    static class Fake implements RuleGuard.Feed {
        String label = "Previous-day break";
        Instant ranAt = Instant.now().minusSeconds(3600);
        final List<Double> rs = new ArrayList<>();
        final List<Instant> at = new ArrayList<>();
        void add(double... r) throws InterruptedException { Thread.sleep(3); for (double x : r) { rs.add(x); at.add(Instant.now()); } }
        public Collection<String> approvedKeys() { return label == null ? List.of() : List.of("K"); }
        public String label(String key) { return label; }
        public String symbol(String key) { return "NIFTY"; }
        public Instant ranAt(String key) { return ranAt; }
        public List<Double> results(String key, Instant since) {
            var out = new ArrayList<Double>();
            for (int i = 0; i < rs.size(); i++) if (at.get(i).isAfter(since)) out.add(rs.get(i));
            return out;
        }
    }

    static RuleGuard guard(Fake f, List<String> alerts) {
        var t = new Telegram(null, "", "", "http://127.0.0.1:1") { @Override public boolean send(String m) { alerts.add(m); return true; } };
        return new RuleGuard(f, null, t, 4, 8, 5, -2.5);
    }

    @Test void guardSwitchesOffThenBackOnAfterANewFinderApproval() throws Exception {
        var f = new Fake(); var alerts = new ArrayList<String>(); var g = guard(f, alerts);
        assertFalse(g.blocked("K"), "a new approval starts on");
        f.add(1.5, -1.0, -1.0, -1.0);
        assertFalse(g.blocked("K"), "three losses are not enough");
        f.add(-1.0);
        assertTrue(g.blocked("K"), "four in a row switches it off at once");
        assertEquals(1, alerts.size());
        assertTrue(alerts.get(0).startsWith("RULE SWITCHED OFF on NIFTY"), alerts.get(0));
        assertTrue(g.blocked("K") && alerts.size() == 1, "only one alert");
        assertEquals("OFF", g.status().get(0).get("state"));
        f.ranAt = Instant.now().minusSeconds(60);   // the finder ran before the switch-off: still off
        assertTrue(g.blocked("K"));
        Thread.sleep(5);
        f.ranAt = Instant.now();                    // the finder ran again after the switch-off and approves again
        assertFalse(g.blocked("K"));
        assertTrue(alerts.get(1).startsWith("RULE BACK ON"), alerts.get(1));
        assertEquals("ON", g.status().get(0).get("state"));
    }

    @Test void finderNoLongerApprovingIsNotAnAlert() throws Exception {
        var f = new Fake(); var alerts = new ArrayList<String>(); var g = guard(f, alerts);
        assertFalse(g.blocked("K"));
        f.label = null; f.add(-1.0, -1.0, -1.0, -1.0, -1.0);
        assertFalse(g.blocked("K"), "nothing is approved, so there is nothing to switch off");
        assertTrue(alerts.isEmpty());
    }
}
