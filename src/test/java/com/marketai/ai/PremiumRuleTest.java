package com.marketai.ai;

import com.marketai.audit.Ohlcv;
import com.marketai.strategy.*;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** One rule for the option's own price, and the same demands on a break for calls and puts. */
class PremiumRuleTest {
    static final double[] FIVE = {-6, -5, -2.1, -2, -1, 0, .1, 3}, ONE = {-3, -.4, -.3, -.1, 0, .1, 2, 12, 12.1};
    static final List<String> KINDS = List.of("BREAKOUT", "PULLBACK", "RETEST", "RANGE", ScalpAi.RECLAIM, ScalpAi.REJECTION, "OTHER");
    static Map<String, Object> option(double five, double one) { var o = LocalScalperTest.option("c1", "CE"); o.put("premiumChangeLast5mPct", five); o.put("premiumChangeLast1mPct", one); return o; }

    @Test void whatChoosesTheOptionAndWhatBuysItAgree() {
        for (String kind : KINDS) for (double five : FIVE) for (double one : ONE) {
            boolean chosen = LocalOptionRanker.refusal(option(five, one), false, kind, true) == null, bought = ScalpFamily.premium(kind, five, one) == null; if (one > LocalOptionRanker.SPIKE_1M) assertFalse(chosen, "a jump of over 12% is never bought"); else assertEquals(bought, chosen, kind + " " + five + " " + one);
        }
    }
    @Test void eachKindHasItsOwnDemand() {
        assertNull(ScalpFamily.premium("BREAKOUT", 1.0, .1)); assertNotNull(ScalpFamily.premium("BREAKOUT", 1.0, 0.0)); assertNotNull(ScalpFamily.premium("BREAKOUT", 0.0, 1.0));
        for (String k : List.of("PULLBACK", "RETEST")) { assertNull(ScalpFamily.premium(k, -1.5, -.1), k + ": it fell while the index came back, and has stopped"); assertNotNull(ScalpFamily.premium(k, -1.5, -1.0), k + ": still falling"); assertNotNull(ScalpFamily.premium(k, -2.5, .5)); assertNotNull(LocalOptionRanker.best(Map.of("options", List.of(option(-1.5, -.1))), false, k, 10).option()); assertNull(LocalOptionRanker.best(Map.of("options", List.of(option(-1.5, -.1))), false, k, 10, LocalRules.OLD).option(), "local-v3 wanted a rise in the last minute"); }
        for (String k : List.of("RANGE", ScalpAi.RECLAIM, ScalpAi.REJECTION)) { assertNull(ScalpFamily.premium(k, -4.5, .2), k + ": it has turned up"); assertNotNull(ScalpFamily.premium(k, -4.5, -.1)); assertNotNull(ScalpFamily.premium(k, -5.5, .2)); }
        for (String k : KINDS) { assertNotNull(ScalpFamily.premium(k, null, 1.0)); assertNotNull(ScalpFamily.premium(k, 1.0, null)); assertNotNull(ScalpFamily.premium(k, 1.0, Double.NaN), "unknown is a no"); }
    }

    /** Candles of 10 points with the level at 100, age candles after the break. mirrored = the same picture upside down. */
    static Map<String, Object> picture(boolean put, double age, double beyond, double body, double close, double wick, Double back) {
        var d = LocalScalperTest.up(); String side = put ? "Down" : "Up"; var f = LocalScalperTest.in(d, "localFacts"); f.put("broken" + side, 24996.0); f.put("brokenAge" + side, age); f.put("beyond" + side, beyond); f.put(put ? "lowerWick" : "upperWick", wick); if (back != null) f.put("retest" + side, back);
        LocalScalperTest.in(d, "lastCandle").putAll(Map.of("green", !put, "bodyShare", body, "closePositionInRange", put ? 1 - close : close)); return d;
    }
    static FalseBreakoutDetector.Kind kind(boolean put, double age, double beyond, double body, double close, double wick, Double back) { return FalseBreakoutDetector.judge(picture(put, age, beyond, body, close, wick, back), put).kind(); }
    @Test void anOlderBreakNeedsAStrongCandleToo() {
        for (boolean put : new boolean[]{false, true}) {
            var W = FalseBreakoutDetector.Kind.WEAK; var C = FalseBreakoutDetector.Kind.CONFIRMED; assertEquals(C, kind(put, 1, .4, .45, .75, .1, .5)); assertEquals(W, kind(put, 1, .4, .39, .75, .1, .5), "body"); assertEquals(W, kind(put, 2, .4, .45, .69, .1, .5), "close"); assertEquals(W, kind(put, 1, .14, .45, .75, .1, .5), "distance"); assertEquals(C, kind(put, 1, .15, .4, .7, .1, .5), "the limits themselves pass");
            assertEquals(W, kind(put, 0, .4, .45, .75, .1, null), "a fresh break keeps the stricter body of 50%"); assertEquals(C, kind(put, 0, .4, .5, .7, .1, null)); assertEquals(W, kind(put, 1, .4, .45, .75, .4, .5), "wick");
            assertEquals(FalseBreakoutDetector.Kind.RETEST, kind(put, 1, .4, .45, .75, .1, .05)); assertEquals(FalseBreakoutDetector.Kind.RETEST, kind(put, 2, .4, .45, .75, .1, -.4)); assertEquals(W, kind(put, 2, .4, .45, .75, .1, -1.2), "too far back"); assertEquals(W, kind(put, 1, .4, .2, .75, .1, .05), "a weak candle is no retest either");
            assertEquals(C, FalseBreakoutDetector.judge(picture(put, 1, .4, .1, .5, .1, .5), put, true).kind(), "local-v3 trusted the colour alone");
        }
    }
    @Test void aRetestIsTradedAsARetest() {
        var d = picture(false, 1, .4, .6, .8, .1, .05); var s = LocalStrategySelector.breakout(d, false, 25000, 10, "TREND_UP"); assertEquals(LocalStrategySelector.Status.READY, s.status(), s.why()); assertEquals("RETEST", s.family()); assertTrue(s.stop() < 24996); var c = LocalStrategySelector.breakout(picture(false, 1, .4, .6, .8, .1, .5), false, 25000, 10, "TREND_UP"); assertEquals("BREAKOUT", c.family()); assertEquals(LocalStrategySelector.Status.NO, LocalStrategySelector.breakout(d, false, 25000, 10, "HIGH_VOLATILITY").status());
        var dec = LocalAgents.scalp(d, true); assertTrue(dec.take()); assertEquals("RETEST", ScalpFamily.of(dec, new ScalpIndicators.Snap(d, 25000, 10, 0, List.of())), "the entry check sees the same kind");
    }
    @Test void factsAreTheSameUpsideDown() {
        var up = new ArrayList<Ohlcv>(); var t = Instant.parse("2026-12-30T04:00:00Z"); for (int i = 0; i < 30; i++) up.add(new Ohlcv(t.plusSeconds(60L * i), 100, 102, 98, 100 + i % 2, 10, 0)); up.add(new Ohlcv(t.plusSeconds(1800), 101, 108, 100, 107, 10, 0)); up.add(new Ohlcv(t.plusSeconds(1860), 105, 109, 102.1, 107.9, 10, 0));
        var down = up.stream().map(b -> new Ohlcv(b.time(), 200 - b.open(), 200 - b.low(), 200 - b.high(), 200 - b.close(), 10, 0)).toList(); var e = new ArrayList<Double>(); for (int i = 0; i < 32; i++) e.add(100.0);
        var a = LocalFacts.of(up, e, e, 4, new double[]{Double.NaN}, new double[]{Double.NaN}); var b = LocalFacts.of(down, e, e, 4, new double[]{Double.NaN}, new double[]{Double.NaN}); assertEquals(1, a.get("brokenAgeUp")); assertEquals(a.get("beyondUp"), b.get("beyondDown")); assertEquals(a.get("retestUp"), b.get("retestDown")); assertEquals(.02, (double) a.get("retestUp"), 1e-9, "the low of the candle after the break, just above the level");
    }
    @Test void scoreSetsOnlyDifferInTheScore() {
        var d = picture(false, 0, .4, .7, .9, .1, null); var now = LocalStrategySelector.breakout(d, false, 25000, 10, "TREND_UP", LocalRules.NOW); for (var r : LocalRules.ALL) { var s = LocalStrategySelector.breakout(d, false, 25000, 10, "TREND_UP", r); assertEquals(now.stop(), s.stop(), 1e-9); assertEquals(now.target(), s.target(), 1e-9); if (now.score() < 100) assertEquals(now.score() - LocalRules.BONUS + r.bonus(), s.score()); }
        var weak = picture(false, 0, .15, .5, .7, .1, null); weak.put("priceVsVwapInRanges", -.5); weak.put("ema9SlopeRanges5bars", .2); int score = LocalStrategySelector.breakout(weak, false, 25000, 10, "TREND_UP").score(); var last = LocalRules.ALL.get(4); assertEquals(score < 65, LocalStrategySelector.breakout(weak, false, 25000, 10, "TREND_UP", last).status() == LocalStrategySelector.Status.NO); assertTrue(LocalStrategySelector.MIN_REVERSAL_SCORE == 60);
    }
}
