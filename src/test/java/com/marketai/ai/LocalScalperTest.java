package com.marketai.ai;

import com.marketai.audit.Candles;
import com.marketai.audit.Ohlcv;
import com.marketai.strategy.ScalpFamily;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.*;

import static com.marketai.ai.LocalStrategySelector.Status.*;
import static org.junit.jupiter.api.Assertions.*;

/** The local (Java) scalper: each setup, waiting, options, false breakouts, bad data and the choice between indices. */
class LocalScalperTest {
    /** A calm uptrend picture for a call; every number is in points, one normal candle = 10 points. */
    static Map<String, Object> up() {
        var d = new LinkedHashMap<String, Object>();
        d.put("symbol", "NIFTY"); d.put("price", 25000.0); d.put("range1m", 10.0); d.put("regime", "TREND_UP"); d.put("trend5m", "UP");
        d.put("ema9AboveEma21", true); d.put("ema9SlopeRanges5bars", 1.0); d.put("priceVsEma21InRanges", 1.0); d.put("priceVsVwapInRanges", 1.5); d.put("ema9_1m", 24995.0);
        d.put("recentHigh20m", 25060.0); d.put("recentLow20m", 24950.0); d.put("dayHigh", 25060.0); d.put("dayLow", 24900.0);
        d.put("lastCandle", new LinkedHashMap<>(Map.of("green", true, "bodyShare", 0.7, "closePositionInRange", 0.9, "rangeInRanges", 1.2)));
        d.put("localFacts", new LinkedHashMap<>(Map.of("dippedUp", false, "turnedUp", false, "upperWick", 0.1, "lowerWick", 0.2, "dayHighBefore", 25060.0, "dayLowBefore", 24900.0, "high6", 25002.0, "low6", 24990.0, "lastClose", 25000.0)));
        d.put("options", List.of(option("c1", "CE"), option("c2", "PE")));
        return d;
    }
    static Map<String, Object> option(String id, String type) {
        var o = new LinkedHashMap<String, Object>();
        o.put("id", id); o.put("type", type); o.put("delta", 0.52); o.put("spreadPct", 0.4); o.put("lot", 75); o.put("askQty", 1500L); o.put("premiumAsk", 120.0); o.put("thetaPerMinute", 0.03);
        o.put("premiumChangeLast5mPct", 2.0); o.put("premiumChangeLast1mPct", 0.6); o.put("costOfMovePct", 15L); o.put("oneLotFitsRisk", true);
        return o;
    }
    @SuppressWarnings("unchecked") static Map<String, Object> in(Map<String, Object> d, String k) { return (Map<String, Object>) d.get(k); }

    @Test void aTrendWithoutARealDipIsNotAPullback() {
        var d = up(); in(d, "localFacts").put("dayHighBefore", 25100.0); d.put("recentHigh20m", 25100.0);
        var s = LocalStrategySelector.pullback(d, false, 25000, 10);
        assertEquals(NO, s.status());
        assertTrue(s.why().contains("no real pullback"), s.why());
        assertFalse(LocalAgents.scalp(d, true).take());
    }

    @Test void aDipThatTurnedIsBoughtAndOneThatHasNotIsWaitedFor() {
        var d = up(); var f = in(d, "localFacts"); f.putAll(Map.of("dippedUp", true, "dipUp", 2.0, "dipExtremeUp", 24988.0, "lastHigh", 25001.0));
        var w = LocalAgents.scalp(d, true);
        assertTrue(w.waiting(), w.reason()); assertFalse(w.put()); assertEquals(25002.0, w.trigger(), 1e-9);
        f.put("turnedUp", true);
        var b = LocalAgents.scalp(d, true);
        assertTrue(b.take(), b.reason());
        assertEquals("PULLBACK", b.family());
        assertEquals(24986.5, b.stop(), 1e-9, "just under the low of the dip");
        assertTrue(b.target() - 25000 >= 1.3 * (25000 - b.stop()));
        assertTrue(b.confidence() >= 0.55 && b.confidence() <= 1);
        assertNull(ScalpAi.invalid(b, 25000, 10, Set.of("c1", "c2"), 0.55));
    }

    @Test void aBreakoutNeedsAConvincingClose() {
        var d = up(); var f = in(d, "localFacts"); f.putAll(Map.of("brokenUp", 24996.0, "brokenAgeUp", 0, "beyondUp", 0.4, "lastHigh", 25001.0));
        var b = LocalAgents.scalp(d, true);
        assertTrue(b.take(), b.reason()); assertEquals("BREAKOUT", b.family());
        f.put("upperWick", 0.6);
        assertEquals(FalseBreakoutDetector.Kind.WEAK, FalseBreakoutDetector.judge(d, false).kind());
        assertTrue(LocalAgents.scalp(d, true).waiting(), "a long wick: wait for follow-through");
        f.put("upperWick", 0.1); d.put("failedBreakoutAbove", true);
        assertEquals(FalseBreakoutDetector.Kind.TRAP, FalseBreakoutDetector.judge(d, false).kind());
        assertFalse(LocalAgents.scalp(d, true).take());
    }

    @Test void aLevelRightInFrontIsNotIgnored() {
        var d = up(); in(d, "localFacts").putAll(Map.of("brokenUp", 24996.0, "brokenAgeUp", 0, "beyondUp", 0.4));
        d.put("prevHigh", 25002.0); // 0.2 of a candle away: the old rule did not see it
        var w = LocalAgents.scalp(d, true);
        assertTrue(w.waiting(), w.reason()); assertEquals(25003.0, w.trigger(), 1e-9);
        d.put("prevHigh", 25010.0);
        var s = LocalAgents.scalp(d, true);
        assertFalse(s.take()); assertEquals("LOW_ROOM", s.skipCode());
        assertTrue(s.stop() < 25000 && s.target() > 25000, "the left-out trade keeps its levels, so it can be followed");
        var m = LocalStrategySelector.room(d, false, s.family(), s.stop()); assertNotNull(m); assertEquals(25010.0, m.level(), 1e-9); assertEquals("yesterday's high", m.levelName()); assertEquals(s.target() - 25000, m.reward(), 1e-9, "the same sums as the rule"); assertTrue(m.rr() < 1.3 && m.required() == 1.3);
    }

    @Test void aRetestOfABrokenLevel() {
        var d = up(); d.put("openingRangeHigh", 24992.0); d.put("dayHigh", 25060.0); in(d, "localFacts").putAll(Map.of("low6", 24993.0, "lastHigh", 25001.0));
        var s = LocalStrategySelector.retest(d, false, 25000, 10);
        assertEquals(READY, s.status(), s.why());
        assertTrue(s.stop() < 24992);
        in(d, "localFacts").put("low6", 24999.0);
        assertEquals(NO, LocalStrategySelector.retest(d, false, 25000, 10).status(), "price has not come back to the level");
    }

    @Test void theEdgeOfASidewaysRange() {
        var d = up(); d.put("regime", "SIDEWAYS"); d.put("trend5m", "MIXED"); d.put("recentLow20m", 24996.0); d.put("recentHigh20m", 25040.0);
        var b = LocalAgents.scalp(d, true);
        assertTrue(b.take(), b.reason()); assertEquals("RANGE", b.family());
        assertTrue(b.target() < 25040, "the target stays inside the range");
        d.put("recentLow20m", 24970.0);
        assertFalse(LocalAgents.scalp(d, true).take(), "the middle of the range is no place to buy");
    }

    @Test void aFailedFallAndAFailedRise() {
        var d = up(); d.put("regime", "MIXED"); d.put("trend5m", "MIXED"); d.put("failedBreakdownBelow", true); d.put("redCandlesInARow", 0); in(d, "localFacts").put("low6", 24988.0);
        var b = LocalAgents.scalp(d, true);
        assertTrue(b.take(), b.reason()); assertEquals(ScalpAi.RECLAIM, b.setup()); assertFalse(b.put()); assertTrue(b.confidence() >= 0.6);
        var p = up(); p.put("regime", "MIXED"); p.put("trend5m", "MIXED"); p.put("failedBreakoutAbove", true); p.put("greenCandlesInARow", 0); p.put("ema9_1m", 25005.0); p.put("ema9SlopeRanges5bars", -1.0);
        in(p, "lastCandle").putAll(Map.of("green", false, "closePositionInRange", 0.1)); in(p, "localFacts").putAll(Map.of("high6", 25012.0));
        var r = LocalAgents.scalp(p, true);
        assertTrue(r.take(), r.reason()); assertEquals(ScalpAi.REJECTION, r.setup()); assertTrue(r.put()); assertEquals("c2", r.optionId());
        assertFalse(LocalAgents.scalp(p, false).take(), "puts switched off");
    }

    @Test void tradesAreSpreadOverTheDay() {
        assertEquals(2, ScalpAi.paperPace(4, 10 * 60)); assertEquals(3, ScalpAi.paperPace(4, 12 * 60)); assertEquals(4, ScalpAi.paperPace(4, 14 * 60));
    }

    @Test void whichSetupsFitWhichMarket() {
        assertTrue(LocalStrategySelector.allowed("TREND_UP", true).isEmpty());
        assertEquals(Set.of("RANGE", "RECLAIM"), LocalStrategySelector.allowed("SIDEWAYS", false));
        for (String unknown : Arrays.asList(null, "", "SOMETHING_NEW", "LOW_VOLATILITY")) assertTrue(LocalStrategySelector.allowed(unknown, false).isEmpty(), "skip in: " + unknown);
        var d = up(); d.put("regime", "SOMETHING_NEW");
        var s = LocalAgents.scalp(d, true); assertFalse(s.take()); assertFalse(s.waiting());
        assertFalse(LocalAgents.scalp(Map.of("symbol", "NIFTY"), true).take(), "no data, no trade");
    }

    @Test void optionsAreRefusedForAReasonAndRankedByCost() {
        var good = option("c1", "CE"); assertNull(LocalOptionRanker.refusal(good, false, "BREAKOUT", true));
        for (var bad : List.of(Map.of("spreadPct", 2.5), Map.of("delta", 0.2), Map.of("askQty", 10L), Map.of("spreadJumped", true), Map.of("premiumChangeLast1mPct", 15.0), Map.of("premiumChangeLast1mPct", -0.1), Map.of("costOfMovePct", 50L), Map.of("oneLotFitsRisk", false))) {
            var o = option("c1", "CE"); o.putAll(bad); assertNotNull(LocalOptionRanker.refusal(o, false, "BREAKOUT", true), bad.toString());
        }
        var noGreeks = option("c1", "CE"); noGreeks.remove("thetaPerMinute");
        assertNotNull(LocalOptionRanker.refusal(noGreeks, false, "BREAKOUT", true), "the others have them, this one does not");
        assertNull(LocalOptionRanker.refusal(noGreeks, false, "BREAKOUT", false), "the feed sends none at all: do not stop trading");
        assertNull(LocalOptionRanker.refusal(noGreeks, false, "BREAKOUT", false));
        var falling = option("c1", "CE"); falling.put("premiumChangeLast5mPct", -1.0);
        assertNotNull(LocalOptionRanker.refusal(falling, false, "BREAKOUT", true)); assertNull(LocalOptionRanker.refusal(falling, false, "PULLBACK", true));
        var thin = option("c1", "CE"); thin.put("askQty", 100L);
        var dear = option("c1", "CE"); dear.put("spreadPct", 1.5);
        assertTrue(LocalOptionRanker.score(good, 10, null, 5) > LocalOptionRanker.score(thin, 10, null, 5));
        assertTrue(LocalOptionRanker.score(good, 10, null, 5) > LocalOptionRanker.score(dear, 10, null, 5));
        assertTrue(LocalOptionRanker.score(good, 10, 50.0, 5) > LocalOptionRanker.score(good, 10, 95.0, 1));
    }

    @Test void badDataStopsNewTrades() {
        var d = up();
        assertNull(MarketAnomalyGuard.check(d, true, 601, 600));
        assertTrue(MarketAnomalyGuard.check(d, false, 601, 600).startsWith("FEED"));
        assertTrue(MarketAnomalyGuard.check(d, true, 605, 600).startsWith("FEED"));
        d.put("price", 25040.0); assertTrue(MarketAnomalyGuard.check(d, true, 601, 600).startsWith("JUMP"));
        d.put("price", 25000.0); in(d, "lastCandle").put("rangeInRanges", 7.0); assertTrue(MarketAnomalyGuard.check(d, true, 601, 600).startsWith("JUMP"));
        assertEquals(615, MarketAnomalyGuard.minuteOf("10:15")); assertEquals(-1, MarketAnomalyGuard.minuteOf(null));
        var g = new MarketAnomalyGuard();
        for (int i = 0; i < 8; i++) assertFalse(g.spreadJumped("o", 0.4));
        assertTrue(g.spreadJumped("o", 1.5)); assertFalse(g.spreadJumped("o", 0.6), "small gaps never count as a jump");
        d.put("lastCandleEnds", "10:00");
        assertNotNull(g.look("NIFTY", d, true, 601, Instant.now())); assertNotNull(g.look("NIFTY", d, true, 601, Instant.now()));
        assertEquals(1, g.recent().size(), "the same warning is listed once");
    }

    @Test void onlyCheckedTradesAreComparedAndOnOneScale() {
        var a = new CrossIndexRanker.Candidate("NIFTY", null, 60, 0.4); var b = new CrossIndexRanker.Candidate("SENSEX", null, 80, 0.1); var c = new CrossIndexRanker.Candidate("BANKNIFTY", "too late", 99, 2.0);
        assertEquals("NIFTY", CrossIndexRanker.rank(List.of(a, b, c)).get(0).symbol()); assertEquals(2, CrossIndexRanker.rank(List.of(a, b, c)).size());
        var none = new CrossIndexRanker.Candidate("SENSEX", null, 80, null);
        assertEquals("SENSEX", CrossIndexRanker.rank(List.of(a, none)).get(0).symbol(), "one has no estimate: rule scores for both");
        assertFalse(CrossIndexRanker.modelApproves(-0.1)); assertFalse(CrossIndexRanker.modelApproves(null)); assertTrue(CrossIndexRanker.modelApproves(0.1));
    }

    @Test void theFactsSeeADipATurnAndABreakThatHolds() {
        var bars = new ArrayList<Ohlcv>(); var day = LocalDate.of(2026, 12, 28); double[] close = new double[30];
        for (int i = 0; i < 30; i++) close[i] = i <= 22 ? 100 + i : i <= 27 ? 122 - 1.2 * (i - 22) : 116 + 2 * (i - 27);
        for (int i = 0; i < 30; i++) { double o = i == 0 ? 100 : close[i - 1]; bars.add(new Ohlcv(day.atTime(9, 15).plusMinutes(i).atZone(Candles.IST).toInstant(), o, Math.max(o, close[i]) + .2, Math.min(o, close[i]) - .2, close[i], 0, 0)); }
        var e9 = new ArrayList<Double>(); var e21 = new ArrayList<Double>(); double a = 100, b = 100;
        for (double c : close) { a += (c - a) * .2; b += (c - b) / 11; e9.add(a); e21.add(b); }
        var f = LocalFacts.of(bars, e9, e21, 2, new double[]{Double.NaN}, new double[]{Double.NaN});
        assertEquals(true, f.get("dippedUp"), f.toString()); assertEquals(true, f.get("turnedUp"));
        assertEquals(false, f.get("dippedDown"));
        var rise = LocalFacts.of(bars.subList(0, 23), e9.subList(0, 23), e21.subList(0, 23), 2, new double[]{120.5}, new double[]{Double.NaN});
        assertEquals(false, rise.get("dippedUp"), "a straight rise is not a pullback");
        assertNotNull(rise.get("brokenUp"));
        assertTrue(LocalFacts.of(bars.subList(0, 5), e9.subList(0, 5), e21.subList(0, 5), 2, new double[0], new double[0]).isEmpty());
    }

    @Test void aModelThatStopsWorkingIsSwitchedOff() {
        var now = Instant.parse("2027-06-01T04:00:00Z"); var good = new ArrayList<ModelDriftMonitor.Seen>(); var bad = new ArrayList<ModelDriftMonitor.Seen>();
        for (int i = 0; i < 40; i++) { good.add(new ModelDriftMonitor.Seen(.55, i % 9 < 5 ? 1.2 : -.9, new double[]{1})); bad.add(new ModelDriftMonitor.Seen(.7, i % 4 == 0 ? 1.0 : -.9, new double[]{1})); }
        assertEquals(ModelDriftMonitor.State.OK, ModelDriftMonitor.check(good, .55, null, null, now.minusSeconds(86400), now).state());
        assertEquals(ModelDriftMonitor.State.OFF, ModelDriftMonitor.check(bad, .55, null, null, null, now).state());
        assertEquals(ModelDriftMonitor.State.LEARNING, ModelDriftMonitor.check(good.subList(0, 10), .55, null, null, null, now).state());
        assertEquals(ModelDriftMonitor.State.OFF, ModelDriftMonitor.check(good, .55, null, null, now.minusSeconds(200L * 86400), now).state());
        assertEquals(ModelDriftMonitor.State.WATCH, ModelDriftMonitor.check(good, .55, null, null, now.minusSeconds(80L * 86400), now).state());
        var moved = new ArrayList<ModelDriftMonitor.Seen>(); for (var s : good) moved.add(new ModelDriftMonitor.Seen(s.probability(), s.netR(), new double[]{9, 9, 9, 9}));
        assertEquals(ModelDriftMonitor.State.OFF, ModelDriftMonitor.check(moved, .55, new double[4], new double[]{1, 1, 1, 1}, null, now).state());
    }

    @Test void theExtraFactsNeedTheNewSchema() {
        var facts = new HashMap<String, Double>(Map.of("rewardToRisk", 1.5, "ruleScore", 70.0));
        assertEquals(11, LocalLearning.vector(LocalLearning.V1, facts, "NIFTY", "CE", "TREND_UP", "BREAKOUT").length);
        var x = LocalLearning.vector(LocalLearning.V2, facts, "NIFTY", "CE", "TREND_UP", "BREAKOUT");
        assertEquals(11 + LocalLearning.EXTRA.size(), x.length); assertEquals(70.0, x[x.length - 1], 1e-9); assertTrue(Double.isNaN(x[11]));
    }
}
