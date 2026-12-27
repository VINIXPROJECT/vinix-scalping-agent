package com.marketai.strategy;

import com.marketai.audit.Candles;
import com.marketai.audit.Ohlcv;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LevelsTest {
    static final LocalDate TODAY = LocalDate.of(2026, 12, 17);

    static Ohlcv bar(LocalDate d, int minute, double lo, double hi) {
        Instant t = d.atTime(minute / 60, minute % 60).atZone(Candles.IST).toInstant();
        return new Ohlcv(t, (lo + hi) / 2, hi, lo, (lo + hi) / 2, 0, 0);
    }

    static Levels.Level lv(double p, String label, int rank) { return new Levels.Level(p, "X", label, rank); }

    @Test void roundStepIsAboutHalfAPercentOfThePrice() {
        assertEquals(100, Levels.roundStep(26000), 1e-9);
        assertEquals(200, Levels.roundStep(59000), 1e-9);
        assertEquals(5, Levels.roundStep(1300), 1e-9);
        assertEquals(1, Levels.roundStep(40), 1e-9);
    }

    @Test void findsYesterdaysLevelsAndDailySwings() {
        var daily = new ArrayList<Ohlcv>();
        double[] hi = {100, 102, 110, 103, 101, 104, 106, 105, 107, 108};   // day 2 is a swing high (110)
        double[] lo = {95, 96, 99, 97, 94, 98, 100, 99, 101, 102};          // day 4 is a swing low (94)
        for (int i = 0; i < hi.length; i++) daily.add(bar(TODAY.minusDays(hi.length - i), 9 * 60 + 15, lo[i], hi[i]));
        var out = Levels.find(List.of(), daily, TODAY, 1.0);
        assertTrue(out.stream().anyMatch(l -> l.kind().equals("PDH") && l.price() == 108));
        assertTrue(out.stream().anyMatch(l -> l.kind().equals("PDL") && l.price() == 102));
        assertTrue(out.stream().anyMatch(l -> l.kind().equals("SWING_HIGH") && l.price() == 110), "110 is above two candles on each side");
        assertTrue(out.stream().anyMatch(l -> l.kind().equals("SWING_LOW") && l.price() == 94));
    }

    @Test void nearbyLevelsAreMergedAndTheStrongerOneIsKept() {
        var merged = Levels.dedupe(List.of(lv(100.0, "round", 4), lv(100.2, "previous-day high", 1), lv(105, "swing", 2)), 2.0);
        assertEquals(2, merged.size());
        assertEquals("previous-day high", merged.get(0).label());
    }

    @Test void clearPathGivesOneRAndTheRuleTarget() {
        var t = Levels.plan(true, 100, 98, 104, List.of(), 1.0);
        assertEquals(102, t.target1(), 1e-9, "1R");
        assertEquals(104, t.target2(), 1e-9);
        assertNull(t.blocker());
        assertTrue(t.note().contains("no support or resistance"));
    }

    @Test void resistanceInTheWayPullsTargetOneJustBeneathIt() {
        var t = Levels.plan(true, 100, 98, 106, List.of(lv(103.5, "previous-day high", 1)), 1.0);
        assertEquals(103.4, t.target1(), 1e-9, "level minus 0.1 x the 5-minute range");
        assertEquals(106, t.target2(), 1e-9);
        assertNotNull(t.blocker());
        assertEquals(0.583, t.blockerShare(), 0.001);
        assertTrue(t.why1().contains("previous-day high"));
    }

    @Test void aLevelThatIsTooCloseDoesNotMoveTargetOne() {
        var t = Levels.plan(true, 100, 98, 106, List.of(lv(100.8, "swing high", 2)), 0.0);
        assertTrue(t.target1() > 101.9 && t.target1() <= 102.0 + 1e-9, "1R above the entry: " + t.target1());
    }

    @Test void shortSideMirrorsTheLongSide() {
        var t = Levels.plan(false, 100, 102, 94, List.of(lv(97, "previous-day low", 1)), 1.0);
        assertEquals(97.1, t.target1(), 1e-9);
        assertEquals(94, t.target2(), 1e-9);
        assertEquals(0.5, t.blockerShare(), 1e-9);
    }

    @Test void roundNumbersShapeTargetOneButAreNotAWarning() {
        var t = Levels.plan(true, 25990, 25970, 26070, List.of(), 2.0);
        assertNull(t.blocker(), "a round number is not a real level for the room check");
        assertEquals(26010, t.target1(), 1e-9, "26000 is only 0.5R away: too close, so Target 1 falls back to 1R");
    }

    @Test void unusableInputsGiveNoPlan() {
        assertNull(Levels.plan(true, 100, 102, 104, List.of(), 1.0), "stop above entry for a long");
        assertNull(Levels.plan(true, 100, 98, 99, List.of(), 1.0), "target below entry for a long");
    }

    @Test void nearestListsTwoPerSide() {
        var out = Levels.nearest(List.of(lv(101, "a", 1), lv(103, "b", 1), lv(105, "c", 1), lv(99, "d", 1), lv(97, "e", 1), lv(95, "f", 1)), 100, 2);
        assertEquals(4, out.size());
        assertEquals(101.0, out.get(0).get("price"));
        assertEquals(99.0, out.get(2).get("price"));
    }
}
