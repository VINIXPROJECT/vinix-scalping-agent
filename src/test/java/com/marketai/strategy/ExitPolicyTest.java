package com.marketai.strategy;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.*;

class ExitPolicyTest {
    // call: entry 100, stop 90 -> R = 10
    @Test void stopStaysUntilUpOneR() {
        assertEquals(90.0, ExitPolicy.trailedStop(true, 100, 90, 100), 1e-9);
        assertEquals(90.0, ExitPolicy.trailedStop(true, 100, 90, 109.9), 1e-9);
    }

    @Test void atOneRTheStopMovesToEntryAndAtOnePointFiveRItTrails() {
        assertEquals(100.0, ExitPolicy.trailedStop(true, 100, 90, 110), 1e-9);
        assertEquals(100.0, ExitPolicy.trailedStop(true, 100, 90, 114.9), 1e-9);
        assertEquals(110.0, ExitPolicy.trailedStop(true, 100, 90, 115), 1e-9);
        assertEquals(115.0, ExitPolicy.trailedStop(true, 100, 90, 120), 1e-9);
    }

    @Test void aPutMirrorsACall() {
        assertEquals(110.0, ExitPolicy.trailedStop(false, 100, 110, 100), 1e-9);
        assertEquals(100.0, ExitPolicy.trailedStop(false, 100, 110, 90), 1e-9);
        assertEquals(85.0, ExitPolicy.trailedStop(false, 100, 110, 80), 1e-9); // best 80: 80 + 5
    }

    @Test void theStopNeverLoosensEvenIfTheBestPriceIsOddlyLow() {
        assertEquals(90.0, ExitPolicy.trailedStop(true, 100, 90, 50), 1e-9);
        assertEquals(90.0, ExitPolicy.trailedStop(true, 100, 90, Double.NaN), 1e-9);
        assertEquals(100.0, ExitPolicy.trailedStop(true, 100, 100, 130), 1e-9); // no risk, nothing to trail
    }

    static ShadowTracker.Shadow tracked(double r, double rTrail) {
        var s = new ShadowTracker.Shadow();
        s.trailTracked = true; s.r = r; s.rTrail = rTrail;
        return s;
    }

    @Test void provenNeedsTwentyTradesAndAGain() {
        var few = new ArrayList<ShadowTracker.Shadow>();
        for (int i = 0; i < 19; i++) few.add(tracked(0, 0.5));
        assertFalse(ExitPolicy.evidence(few).proven(), "19 trades is too few");
        var enough = new ArrayList<ShadowTracker.Shadow>();
        for (int i = 0; i < 20; i++) enough.add(tracked(0, 0.1));
        assertTrue(ExitPolicy.evidence(enough).proven());
        var noGain = new ArrayList<ShadowTracker.Shadow>();
        for (int i = 0; i < 20; i++) noGain.add(tracked(0.2, 0.22));
        assertFalse(ExitPolicy.evidence(noGain).proven(), "gain below 0.05R");
        var worse = new ArrayList<ShadowTracker.Shadow>();
        for (int i = 0; i < 20; i++) worse.add(tracked(0.5, -0.1));
        assertFalse(ExitPolicy.evidence(worse).proven());
        assertEquals(0, ExitPolicy.evidence(new ArrayList<>()).tracked());
    }

    @Test void untrackedTradesAreIgnored() {
        var list = new ArrayList<ShadowTracker.Shadow>();
        var s = new ShadowTracker.Shadow(); s.r = 3; list.add(s);
        assertEquals(0, ExitPolicy.evidence(list).tracked());
    }
}
