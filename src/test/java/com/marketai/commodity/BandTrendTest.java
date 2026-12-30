package com.marketai.commodity;

import com.marketai.audit.Ohlcv;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class BandTrendTest {
    static final Instant T0 = Instant.parse("2026-10-01T03:30:00Z");

    /** 120 quiet 2-hour candles around 300, then the given ones: {open, high, low, close}. */
    static List<Ohlcv> bars(double[]... tail) {
        var l = new ArrayList<Ohlcv>(); double prev = 300;
        for (int i = 0; i < 120; i++) { double c = 300 + 2 * Math.sin(i / 3.0); l.add(new Ohlcv(T0.plusSeconds(7200L * i), prev, Math.max(prev, c) + 0.3, Math.min(prev, c) - 0.3, c, 100, 0)); prev = c; }
        for (var b : tail) l.add(new Ohlcv(T0.plusSeconds(7200L * l.size()), b[0], b[1], b[2], b[3], 100, 0));
        return l;
    }
    static BandTrend.Lines lines(double[]... tail) { return new BandTrend.Lines(bars(tail)); }

    @Test void bandsAreTheSpreadOfTheLast100Closes() {
        var x = lines(); int i = x.n - 1; double sum = 0, sq = 0; for (int j = i - 99; j <= i; j++) sum += x.c[j]; double m = sum / 100; for (int j = i - 99; j <= i; j++) sq += (x.c[j] - m) * (x.c[j] - m);
        assertEquals(m, x.mid[i], 1e-9); assertEquals(m + 2 * Math.sqrt(sq / 100), x.upper[i], 1e-9); assertEquals(m - 2 * Math.sqrt(sq / 100), x.lower[i], 1e-9);
        assertTrue(Double.isNaN(x.upper[98]) && Double.isFinite(x.upper[99]), "not before 100 candles");
    }
    @Test void supertrendIsGreenWhenPriceClimbsAndRedWhenItFalls() {
        var up = new ArrayList<double[]>(); double p = 300; for (int i = 0; i < 15; i++) { up.add(new double[]{p, p + 4, p - 0.5, p + 3.5}); p += 3.5; }
        var x = lines(up.toArray(double[][]::new)); assertEquals(1, x.dir[x.n - 1]); assertTrue(x.st[x.n - 1] < x.c[x.n - 1]);
        var dn = new ArrayList<double[]>(); p = 300; for (int i = 0; i < 15; i++) { dn.add(new double[]{p, p + 0.5, p - 4, p - 3.5}); p -= 3.5; }
        var y = lines(dn.toArray(double[][]::new)); assertEquals(-1, y.dir[y.n - 1]); assertTrue(y.st[y.n - 1] > y.c[y.n - 1]);
        for (int i = 1; i < y.n; i++) if (y.dir[i] < 0 && y.dir[i - 1] < 0) assertTrue(y.st[i] <= y.st[i - 1] + 1e-9, "a red line only comes down");
    }
    @Test void aGreenCandleBackFromTheLowerBandBuys() {
        var x = lines(); double lo = x.lower[x.n - 1];
        var b = lines(new double[]{lo + 1, lo + 2, lo - 2, lo + 1.5}); var s = BandTrend.buy(b, b.n - 1);
        assertTrue(s.fired()); assertEquals(BandTrend.BAND, s.why()); assertEquals(lo - 2, s.stop(), 1e-9);
        var red = lines(new double[]{lo + 1, lo + 2, lo - 2, lo + 0.5 - 1}); assertNotEquals(BandTrend.BAND, BandTrend.buy(red, red.n - 1).why(), "a red candle is no reversal");
        var under = lines(new double[]{lo - 3, lo - 1.5, lo - 4, lo - 2}); assertNotEquals(BandTrend.BAND, BandTrend.buy(under, under.n - 1).why(), "it must close back above the band");
    }
    static BandTrend.Lines walk(long seed) {
        var l = new ArrayList<double[]>(); double p = 300; var r = new Random(seed);
        for (int i = 0; i < 300; i++) { double c = p + r.nextGaussian() * 3 + 0.4 * Math.sin(i / 9.0); l.add(new double[]{p, Math.max(p, c) + Math.abs(r.nextGaussian()), Math.min(p, c) - Math.abs(r.nextGaussian()), c}); p = c; }
        return lines(l.toArray(double[][]::new));
    }
    @Test void theSupertrendTurningGreenBuysOnlyOnTheTurn() {
        var x = walk(7); int turns = 0;
        for (int i = 101; i < x.n; i++) {
            var s = BandTrend.buy(x, i); boolean turn = x.dir[i] > 0 && x.dir[i - 1] < 0, band = x.l[i] <= x.lower[i] && x.c[i] > x.o[i] && x.c[i] > x.lower[i];
            if (turn && !band) { turns++; assertEquals(BandTrend.TREND, s.why()); assertEquals(x.st[i], s.stop(), 1e-9); assertTrue(x.c[i] > x.st[i]); }
            if (!turn && !band) assertFalse(s.fired(), "no turn and no band touch: no buy");
        }
        assertTrue(turns > 2, "the walk has turns");
    }
    @Test void aSellNeedsAllThree() {
        var x = lines(); double hi = x.upper[x.n - 1];
        var green = lines(new double[]{hi - 1, hi + 2, hi - 1.5, hi - 0.5}); var g = BandTrend.sell(green, green.n - 1); assertFalse(g.fired(), "no red candle");
        var red = lines(new double[]{hi - 0.5, hi + 2, hi - 1.5, hi - 1}); var r = BandTrend.sell(red, red.n - 1);
        assertEquals(red.dir[red.n - 1] < 0 && red.c[red.n - 1] < red.st[red.n - 1], r.fired(), "fires exactly when the Supertrend is red and above the close"); assertEquals(3, r.checks().size());
        assertTrue(r.checks().get(0).ok() && r.checks().get(1).ok());
    }
    @Test void exitsOfABuy() {
        var x = lines(); int i = x.n - 1; var p = new BandTrend.Position(); p.side = 1; p.why = BandTrend.TREND; p.armed = true; p.floor = 0;
        var touch = lines(new double[]{x.c[i], x.upper[i] + 1, x.c[i] - 0.2, x.c[i] + 0.5}); assertEquals("Touched the upper band", BandTrend.afterCandle(p, touch, touch.n - 1));
        var band = new BandTrend.Position(); band.side = 1; band.why = BandTrend.BAND; band.floor = x.c[i] - 1;
        var below = lines(new double[]{x.c[i], x.c[i] + 0.2, x.c[i] - 3, x.c[i] - 2}); int j = below.n - 1;
        if (below.c[j] < below.st[j]) assertEquals("Closed below the low of the touch candle", BandTrend.afterCandle(band, below, j), "not armed: the Supertrend close does not count, the touch low does");
        var ok = new BandTrend.Position(); ok.side = 1; ok.why = BandTrend.BAND; ok.floor = x.c[i] - 5; var still = lines(new double[]{x.c[i], x.c[i] + 0.2, x.c[i] - 3, x.c[i] - 2});
        if (still.c[j] < still.st[j]) assertNull(BandTrend.afterCandle(ok, still, j), "below the red line but above the touch low: it stays");
    }
    @Test void exitsOfASell() {
        var x = lines(); int i = x.n - 1; var p = new BandTrend.Position(); p.side = -1; p.armed = true;
        var touch = lines(new double[]{x.c[i], x.c[i] + 0.1, x.lower[i] - 1, x.c[i] - 0.5}); assertEquals("Touched the lower band", BandTrend.afterCandle(p, touch, touch.n - 1));
        assertEquals("Touched the lower band", BandTrend.live(p, x, i, x.lower[i] - 0.01)); assertNull(BandTrend.live(p, x, i, x.lower[i] + 0.5));
    }
    @Test void historyHoldsOnePositionAtATime() {
        var x = walk(7); var h = BandTrend.history(x); assertFalse(h.isEmpty(), "some trades in 300 candles");
        for (int i = 1; i < h.size(); i++) assertFalse(h.get(i).in().isBefore(h.get(i - 1).out()), "a new one only after the last ended");
        for (var t : h) if (t.out() != null) assertTrue(t.out().isAfter(t.in()));
    }
}
