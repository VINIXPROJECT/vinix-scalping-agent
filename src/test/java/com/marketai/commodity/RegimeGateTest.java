package com.marketai.commodity;

import com.marketai.audit.Ohlcv;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** The Market type agent as an entry filter, the 50 EMA filters of the lab and the higher candles without a look ahead. */
class RegimeGateTest {
    static final Instant T0 = Instant.parse("2026-12-01T03:30:00Z");

    /** 15-minute candles: drift per candle, wiggle size, seed. */
    static List<Ohlcv> bars(int n, double drift, double wiggle, long seed) {
        var r = new Random(seed); var l = new ArrayList<Ohlcv>(); double p = 300;
        for (int i = 0; i < n; i++) { double c = p + drift + wiggle * Math.sin(i / 2.0) + r.nextGaussian() * 0.05; l.add(new Ohlcv(T0.plusSeconds(900L * i), p, Math.max(p, c) + 0.2, Math.min(p, c) - 0.2, c, 100, 1000)); p = c; }
        return l;
    }
    static Tech tech(List<Ohlcv> b) { return new Tech(b, 15, 30, 50); }
    static final RegimeGate.Policy CONSERVATIVE = RegimeGate.Policy.conservative(false, false);

    @Test void sidewaysRefusesBothSides() {
        var t = tech(bars(300, 0, 1.0, 1)); int i = t.n - 1; var b = RegimeGate.check(t, i, 1, CONSERVATIVE, 22, null); var s = RegimeGate.check(t, i, -1, CONSERVATIVE, 22, null);
        assertNotEquals(Regime.TREND_UP, b.regime()); assertNotEquals(Regime.TREND_DOWN, b.regime());
        assertFalse(b.pass(), b.reason()); assertFalse(s.pass(), s.reason()); assertTrue(b.reason().contains("Market type agent")); assertTrue(b.reason().contains("ADX"), "the values are written down");
        assertEquals(b.regime().name(), b.facts().get("regime")); assertNotNull(b.facts().get("crosses40"));
    }
    @Test void aTrendAllowsItsOwnSideOnlyAndTheMirrorIsTheSame() {
        var up = tech(bars(300, 0.6, 0.1, 2)); int i = up.n - 1; assertEquals(Regime.TREND_UP, Regime.read(up, i, 22));
        assertTrue(RegimeGate.check(up, i, 1, CONSERVATIVE, 22, null).pass(), "buy with the trend"); assertFalse(RegimeGate.check(up, i, -1, CONSERVATIVE, 22, null).pass(), "no sell against it");
        var down = tech(mirror(bars(300, 0.6, 0.1, 2))); assertEquals(Regime.TREND_DOWN, Regime.read(down, i, 22));
        assertTrue(RegimeGate.check(down, i, -1, CONSERVATIVE, 22, null).pass(), "sell with the trend"); assertFalse(RegimeGate.check(down, i, 1, CONSERVATIVE, 22, null).pass(), "no buy against it");
        var a = RegimeGate.check(up, i, 1, CONSERVATIVE, 22, null); var b = RegimeGate.check(down, i, -1, CONSERVATIVE, 22, null); assertEquals(a.slope10(), b.slope10(), 1e-9); assertEquals(a.crosses(), b.crosses());
    }
    /** The same market upside down, around 600. */
    static List<Ohlcv> mirror(List<Ohlcv> l) { return l.stream().map(b -> new Ohlcv(b.time(), 600 - b.open(), 600 - b.low(), 600 - b.high(), 600 - b.close(), b.volume(), b.oi())).toList(); }

    @Test void unknownOrTooFewCandlesIsANo() {
        var t = tech(bars(40, 0.6, 0.1, 3)); var r = RegimeGate.check(t, t.n - 1, 1, CONSERVATIVE, 22, null); assertEquals(Regime.UNKNOWN, r.regime()); assertFalse(r.pass());
        assertNull(r.checks().get(0).ok(), "not known, which counts as a no"); assertFalse(RegimeGate.check(null, 0, 1, CONSERVATIVE, 22, null).pass());
    }
    @Test void breakoutAndJumpyAreSeparateSettings() {
        assertFalse(CONSERVATIVE.allowed().contains(Regime.BREAKOUT_TRANSITION)); assertFalse(CONSERVATIVE.allowed().contains(Regime.HIGH_VOLATILITY));
        assertTrue(RegimeGate.Policy.conservative(true, false).allowed().contains(Regime.BREAKOUT_TRANSITION)); assertTrue(RegimeGate.Policy.conservative(false, true).allowed().contains(Regime.HIGH_VOLATILITY));
        assertFalse(CONSERVATIVE.allowed().contains(Regime.SIDEWAYS) || CONSERVATIVE.allowed().contains(Regime.LOW_VOLATILITY));
    }
    @Test void flatEmaAndRepeatedCrossesAreCaught() {
        var t = tech(bars(300, 0, 1.0, 4)); int i = t.n - 1;
        var slope = RegimeGate.check(t, i, 1, new RegimeGate.Policy("slope", null, 0.5, Double.NaN, 0, false), 22, null); assertFalse(slope.pass(), slope.reason()); assertTrue(Math.abs(slope.slope10()) < 0.5);
        var crosses = RegimeGate.check(t, i, 1, new RegimeGate.Policy("crosses", null, Double.NaN, Double.NaN, 2, false), 22, null); assertTrue(t.crosses[i] > 2, "the flat line is crossed again and again"); assertFalse(crosses.pass());
        var up = tech(bars(300, 0.6, 0.1, 5)); assertTrue(RegimeGate.check(up, up.n - 1, 1, new RegimeGate.Policy("slope", null, 0.5, Double.NaN, 3, false), 22, null).pass());
        assertFalse(RegimeGate.check(up, up.n - 1, -1, new RegimeGate.Policy("slope", null, 0.5, Double.NaN, 0, false), 22, null).pass(), "a sell needs the line going down");
    }
    @Test void aRefusedReadyDecisionIsRefusedWithTheReason() {
        var t = tech(bars(300, 0, 1.0, 6)); var r = RegimeGate.check(t, t.n - 1, 1, CONSERVATIVE, 22, null);
        var ready = new EmaFibStrategy.Decision(EmaFibStrategy.State.READY, 1, T0, T0, 300, 299, 303, 1, null, List.of(Check.of("50 EMA cross", true, "x")), "All signal checks passed");
        var d = RegimeGate.apply(ready, r); assertEquals(EmaFibStrategy.State.REFUSED, d.state()); assertTrue(d.text().contains("Market type agent")); assertEquals(1 + r.checks().size(), d.checks().size());
        var wait = new EmaFibStrategy.Decision(EmaFibStrategy.State.WAIT, 1, T0, T0, 300, 299, 0, 1, null, List.of(), "Waiting"); assertEquals(EmaFibStrategy.State.WAIT, RegimeGate.apply(wait, r).state());
        var none = new EmaFibStrategy.Decision(EmaFibStrategy.State.NONE, 1, T0, null, 0, 0, 0, 0, null, List.of(), "No cross"); assertTrue(none == RegimeGate.apply(none, r));
    }
    @Test void theRegimeRuleOnlyTakesTradesAwayFromItsBaseline() {
        var k = new CommodityConfig(); k.globalWindow = "off"; k.maxRisk = 99_000; k.dailyLoss = 999_000; var inv = new InventoryWatch(k, u -> ""); var crude = CommoditySpec.of("CRUDE");
        for (long seed = 1; seed <= 4; seed++) { var b = CommodityTest.days(seed, 20, 5000, 1); var with = CommodityBacktest.run(CrossStrategy.REGIME, crude, 5, b, k, inv); var without = CommodityBacktest.run(CrossStrategy.BOTH, crude, 5, b, k, inv);
            assertTrue(with.stats().trades() <= without.stats().trades(), "seed " + seed); assertEquals(CrossStrategy.REGIME_NAME, with.rules()); }
    }
    @Test void theHigherCandlesNeverLookAhead() {
        var b = bars(400, 0.3, 0.4, 7); var big = new Tech(Tech.bigger(b, 60), 60, 60);
        for (int i = 100; i < b.size(); i += 7) {
            var end = b.get(i).time().plusSeconds(900); var known = b.stream().filter(x -> x.time().plusSeconds(900).compareTo(end) <= 0).toList(); var only = new ArrayList<>(Tech.bigger(known, 60));
            if (!only.isEmpty() && only.get(only.size() - 1).time().plusSeconds(3600).isAfter(end)) only.remove(only.size() - 1); // a 60-minute candle that is not finished yet is not known
            var fair = new Tech(only, 60, 60); assertEquals(fair.trend(end), big.trend(end), "at " + end);
        }
    }
    @Test void theCrossFamilyKeepsAnUnrestrictedBaselineAndRealFilters() {
        assertTrue(Family.EMA50_CROSS.fits(Regime.TREND_UP, 1)); assertTrue(Family.EMA50_CROSS.fits(Regime.TREND_DOWN, -1)); assertFalse(Family.EMA50_CROSS.fits(Regime.SIDEWAYS, 1)); assertFalse(Family.EMA50_CROSS.fits(Regime.TREND_UP, -1));
        var base = Plan.parse("ema50-cross.BUY.15m.2R"); assertFalse(base.regime()); assertFalse(base.gated(), "the baseline stays unrestricted");
        var p = Plan.parse("ema50-cross.SELL.5m.2R+regime=on+slope=0.5+crosses=3+htf=on"); assertTrue(p.gated()); assertEquals(0.5, p.minSlope()); assertEquals(3, p.maxCrosses()); assertTrue(p.higher()); assertEquals(EnumSet.of(Regime.TREND_UP), p.gate().allowed());
        assertTrue(Plan.parse("ema50-cross.BUY.5m.2R+regime=breakout").gate().allowed().contains(Regime.BREAKOUT_TRANSITION)); assertEquals(25.0, Plan.parse("ema50-cross.BUY.5m.2R+regime=on+adx=25").adx());
        assertThrows(IllegalArgumentException.class, () -> Plan.parse("vwap.BUY.5m.2R+slope=0.5")); assertThrows(IllegalArgumentException.class, () -> Plan.parse("vwap.BUY.5m.2R+regime=breakout"));
        var c = new LabConfig(); assertEquals(60L, c.plans.stream().filter(Plan::gated).count()); for (var x : c.plans) if (x.gated()) assertEquals(2.0, x.targetR(), "same targets as the baseline they are compared with");
        assertEquals(new CommodityConfig().adx("NATGAS"), c.tune.get("NATGAS").adxTrend); assertEquals(new CommodityConfig().adx("ZINC"), c.tune.get("ZINC").adxTrend, "one ADX setting for the desk and the lab");
    }
}
