package com.marketai.strategy;

import com.marketai.audit.Candles;
import com.marketai.audit.Ohlcv;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class StrategyFinderTest {
    static Ohlcv bar(LocalDate d, int m, double o, double h, double l, double c) {
        return new Ohlcv(d.atTime(m / 60, m % 60).atZone(Candles.IST).toInstant(), o, h, l, c, 0, 0);
    }

    static List<LocalDate> sessions(int n) {
        var out = new ArrayList<LocalDate>();
        LocalDate d = LocalDate.of(2026, 6, 22);
        while (out.size() < n) { if (d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY) out.add(d); d = d.plusDays(1); }
        return out;
    }

    /** Pure random walk: no rule can have a real edge. */
    static List<Ohlcv> randomWalk(int days, long seed) {
        var r = new Random(seed); var out = new ArrayList<Ohlcv>(); double px = 26000;
        for (LocalDate d : sessions(days))
            for (int m = Candles.OPEN_MIN; m < Candles.CLOSE_MIN; m++) {
                double c = px + r.nextGaussian() * 6;
                out.add(bar(d, m, px, Math.max(px, c) + Math.abs(r.nextGaussian()) * 2, Math.min(px, c) - Math.abs(r.nextGaussian()) * 2, c));
                px = c;
            }
        return out;
    }

    /** Every day: noise until 10:30, a quiet 5-minute base, then a breakout that keeps trending up for 40 minutes. */
    static List<Ohlcv> trendingBreakouts(int days, long seed) {
        var r = new Random(seed); var out = new ArrayList<Ohlcv>(); double px = 26000;
        for (LocalDate d : sessions(days))
            for (int m = Candles.OPEN_MIN; m < Candles.CLOSE_MIN; m++) {
                double drift = m < 10 * 60 + 25 ? 0.15 : m < 10 * 60 + 30 ? 0 : m < 11 * 60 + 10 ? 2.0 : 0;
                double noise = m >= 10 * 60 + 25 && m < 10 * 60 + 30 ? 0.3 : 3;
                double c = px + drift + r.nextGaussian() * noise;
                out.add(bar(d, m, px, Math.max(px, c) + 1, Math.min(px, c) - 1, c));
                px = c;
            }
        return out;
    }

    @Test void noEdgeMeansNothingIsApproved() {
        long t0 = System.nanoTime();
        var o = StrategyFinder.search("NSE_INDEX|Nifty 50", "NIFTY", randomWalk(45, 7), 15 * 60 + 15, 0.005, 2.4, 3, null);
        double secs = (System.nanoTime() - t0) / 1e9;
        System.out.printf("random walk: %d variants in %.1f s; verdict: %s%n", o.variantsTried(), secs, o.verdict());
        assertNull(o.approvedId(), "a random market must not produce an approved rule: " + o.verdict());
        assertEquals(StrategyFinder.gridFor("NSE_INDEX|Nifty 50").size(), o.variantsTried());
        assertNull(o.callsId(), "a random market must not produce an approved calls-only rule either: " + o.verdict());
        assertTrue(o.cutoff().isAfter(o.from()) && o.cutoff().isBefore(o.to()));
    }

    @Test void aRealRepeatingPatternIsFoundAndApproved() {
        var o = StrategyFinder.search("NSE_INDEX|Nifty 50", "NIFTY", trendingBreakouts(60, 11), 15 * 60 + 15, 0.002, 1.0, 3, null);
        System.out.println("trending: " + o.verdict() + " -> " + o.approvedLabel());
        assertNotNull(o.approvedId(), o.verdict());
        assertTrue(o.approvedUnseen().avgR() > 0 && o.approvedUnseen().trades() >= StrategyFinder.MIN_UNSEEN_TRADES);
        assertNotNull(StrategyFinder.variant(o.approvedId()));
    }

    @Test void gridIsUniqueAndCoversBothFamilies() {
        var ids = new java.util.HashSet<String>();
        for (var v : StrategyFinder.GRID) assertTrue(ids.add(v.id()), "duplicate " + v.id());
        assertTrue(StrategyFinder.GRID.stream().anyMatch(v -> v.family().equals("scalp") && v.id().endsWith("-trend-nomid")));
        assertTrue(StrategyFinder.GRID.stream().anyMatch(v -> v.family().equals("orb") && v.timeStopMinutes() == 120));
        System.out.println("grid size " + StrategyFinder.GRID.size());
    }

    @Test void revisedScalpVariantsAreInTheGridBesideTheOriginal() {
        assertTrue(StrategyFinder.GRID.stream().anyMatch(v -> v.id().equals(StrategyFinder.SCALP_OLD_ID)));
        long revised = StrategyFinder.GRID.stream().filter(v -> v.id().startsWith("scalp2-")).count();
        assertEquals(8, (int) revised);
        assertTrue(StrategyFinder.GRID.stream().filter(v -> v.id().startsWith("scalp2-")).allMatch(v -> v.callsOnly() && v.family().equals("scalp")));
        assertTrue(StrategyFinder.SECOND_TIER_IDS.contains("scalp2-t1.5-m15-b5"));
    }

    @Test void originalAndRevisedScalpAreReportedSideBySide() {
        var zero = SetupBacktester.Stats.of(List.of());
        var old = new StrategyFinder.Score(StrategyFinder.SCALP_OLD_ID, "old", zero, zero, zero, 0);
        var a = new StrategyFinder.Score("scalp2-a", "Scalp revised (calls): a", stats(0.10), zero, zero, 0);
        var b = new StrategyFinder.Score("scalp2-b", "Scalp revised (calls): b", stats(0.30), zero, zero, 0);
        var other = new StrategyFinder.Score("orb-x", "orb", stats(0.90), zero, zero, 0);
        var all = List.of(other, old, a, b);
        assertTrue(old == StrategyFinder.scalpOld(all));
        assertTrue(b == StrategyFinder.scalpNew(all));
        assertNull(StrategyFinder.scalpNew(List.of(other, old)));
        assertNull(StrategyFinder.scalpOld(List.of(other)));
    }

    private static SetupBacktester.Stats stats(double avgR) {
        return new SetupBacktester.Stats(10, 50, avgR, avgR * 10, 1.5, 1.0, 2);
    }

    @Test void aRuleThatOnlyWorkedInOneStretchIsRejected() {
        var good = new SetupBacktester.Stats(60, 55, 0.3, 18, 1.8, 3, 3);
        var last = new SetupBacktester.Stats(8, 55, 0.2, 1.6, 1.4, 2, 2);
        assertNull(StrategyFinder.rejection(new StrategyFinder.Score("a", "A", good, good, last, 2, java.util.List.of(0.2, 0.3, -0.1, 0.4)), "NIFTY", 0));
        String no = StrategyFinder.rejection(new StrategyFinder.Score("a", "A", good, good, last, 2, java.util.List.of(-0.2, 1.3, -0.1, 0.4)), "NIFTY", 0);
        assertTrue(no != null && no.contains("not steady"), no);
        var deep = new SetupBacktester.Stats(60, 55, 0.3, 18, 1.8, 14, 3);
        assertNotNull(StrategyFinder.rejection(new StrategyFinder.Score("a", "A", good, deep, last, 2, java.util.List.of(0.2, 0.3, 0.1, 0.4)), "NIFTY", 0), "a 14R fall is too deep");
        assertNull(StrategyFinder.rejection(new StrategyFinder.Score("a", "A", good, good, last, 2), "NIFTY", 0), "older saved results have no periods");
    }
}
