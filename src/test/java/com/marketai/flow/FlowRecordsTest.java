package com.marketai.flow;

import com.marketai.audit.Ohlcv;
import com.marketai.market.*;
import com.marketai.phase4.NoJournal;
import com.marketai.strategy.*;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.*;

import static com.marketai.flow.FlowTest.at;
import static org.junit.jupiter.api.Assertions.*;

/** The stream of each future, the limits for the age of a trade, results that are never mixed, and what a model may learn from. */
class FlowRecordsTest {
    static final Instant T = at(11, 0, 0); static final String I = "NSE_INDEX|Nifty 50", F = "NSE_FO|1";
    static List<Ohlcv> bar(Instant start, double volume) { return List.of(new Ohlcv(start, 100, 101, 99, 100, volume, 0)); }

    @Test void aQuietFutureIsNotALostOne() {
        var h = new FutureHealth(); assertFalse(h.look(I, F, T, T.minusSeconds(600), true, List.of(), T.plusSeconds(5))); assertEquals("LIVE", h.view(I, T).get("state"));
        h.look(I, F, T, T.minusSeconds(600), true, bar(T.minusSeconds(60), 500), T.plusSeconds(50)); assertEquals("QUIET", h.view(I, T).get("state"), "the volume is from before the last price"); assertTrue(h.toAsk(T.plusSeconds(50)).isEmpty());
        h.look(I, F, T, T.minusSeconds(600), true, bar(T.plusSeconds(60), 0), T.plusSeconds(65)); assertEquals("UNCLEAR", h.view(I, T).get("state")); assertTrue(h.toAsk(T.plusSeconds(65)).isEmpty()); assertEquals(List.of(F), h.toAsk(T.plusSeconds(100)), "asking again costs nothing after a minute and a half");
        h = new FutureHealth(); assertTrue(h.look(I, F, T, T.minusSeconds(600), true, bar(T, 300), T.plusSeconds(62)), "traded after the last price: the stream is gone"); assertEquals("LOST", h.view(I, T).get("state")); assertFalse(h.look(I, F, T, T.minusSeconds(600), true, bar(T, 300), T.plusSeconds(67)), "said once");
        h.look(I, F, T, T.minusSeconds(600), false, bar(T, 300), T.plusSeconds(70)); assertEquals("LINE_DOWN", h.view(I, T).get("state"), "a broken line is not the fault of one contract"); assertTrue(h.toAsk(T.plusSeconds(70)).isEmpty()); h.look(I, null, null, T, true, List.of(), T); assertEquals("NO_CONTRACT", h.view(I, T).get("state"));
    }
    @Test void eachFutureIsRepairedByItself() {
        var h = new FutureHealth(); String b = "NSE_INDEX|Nifty Bank", g = "NSE_FO|2"; var now = T.plusSeconds(62); h.look(I, F, T, T.minusSeconds(600), true, bar(T, 300), now); h.look(b, g, now, T.minusSeconds(600), true, List.of(), now); assertEquals(List.of(F), h.toAsk(now)); h.asked(F, true, now);
        assertTrue(h.toAsk(now.plusSeconds(29)).isEmpty()); assertEquals(List.of(F), h.toAsk(now.plusSeconds(31))); h.asked(F, true, now.plusSeconds(31)); assertTrue(h.toAsk(now.plusSeconds(60)).isEmpty(), "longer pauses"); assertEquals(List.of(F), h.toAsk(now.plusSeconds(92))); h.asked(F, false, now.plusSeconds(92)); assertEquals(true, h.view(I, now).get("needsHelp")); assertEquals(true, h.view(I, now).get("sendFailed"));
        h.asked(F, true, now.plusSeconds(200)); h.look(I, F, now.plusSeconds(203), T.minusSeconds(600), true, List.of(), now.plusSeconds(204)); var v = h.view(I, now); assertEquals("LIVE", v.get("state")); assertEquals(1, v.get("recovered")); assertEquals(4, v.get("asked")); assertEquals(false, v.get("needsHelp")); assertEquals(0, h.view(b, now).get("asked"));
    }
    @Test void aLostStreamStartsTheNumbersAgain() {
        var f = FlowBreakTest.ready(); var end = FlowBreakTest.END; f.contractLost(FlowBreakTest.FUT); assertEquals("RECOVERING", f.quality(FlowBreakTest.FUT, end).problem()); assertNull(f.recent(FlowBreakTest.FUT, 1, end));
        for (int i = 1; i <= 25; i++) FlowBreakTest.second(f, end.plusSeconds(i), 0, false); FlowBreakTest.second(f, end.plusSeconds(26), FlowBreakTest.V + 70_000, true); assertEquals(70_000, f.stats(FlowBreakTest.FUT, end.plusSeconds(26)).missed(), 1e-9, "no fake burst of buying"); assertEquals("RECOVERING", f.quality(FlowBreakTest.FUT, end.plusSeconds(26)).problem());
    }

    static FlowBoard.EntryFlow aged(Long tradeAge) { var q = new FlowTracker.Quality(null, 1.0, 50, 1000, 10, 300, 0L, 1, tradeAge, false, 600, 400, 45); var f = FlowDataTest.named(4, 0, 5); return new FlowBoard.EntryFlow(f, .4, null, .4, q, f, .1, null, null); }
    @Test void everyRuleHasItsOwnLimitForTheAgeOfATrade() {
        var e = aged(20L); assertFalse(FlowRule.FRESH15.judge(e, false, 45).ok()); assertTrue(FlowRule.FRESH30.judge(e, false, 45).ok()); assertTrue(FlowRule.FRESH45.judge(e, false, 45).ok()); assertTrue(FlowRule.STRICT.judge(e, false, 45).ok());
        var v = FlowRule.FRESH15.judge(e, false, 45); assertEquals("STALE_TRADES", v.code()); assertTrue(v.missing()); assertEquals("last known trade 20 s ago", v.seen()); assertEquals("at most 15 s", v.need());
        assertTrue(FlowRule.FRESH15.judge(aged(15L), false, 45).ok()); assertFalse(FlowRule.FRESH30.judge(aged(31L), false, 45).ok()); assertFalse(FlowRule.FRESH45.judge(aged(46L), false, 60).ok()); assertTrue(FlowRule.STRICT.judge(aged(46L), false, 60).ok(), "the baseline follows its setting"); assertFalse(FlowRule.STRICT.judge(e, false, 10).ok()); assertTrue(FlowRule.FRESH30.judge(e, false, 10).ok()); assertFalse(FlowRule.FRESH15.judge(aged(null), false, 45).ok());
        for (var r : List.of(FlowRule.FRESH15, FlowRule.FRESH30, FlowRule.FRESH45, FlowRule.DEPTH)) { assertFalse(r.judge(FlowDataTest.e(3, 0, 5, .4, .4), false, 45).ok(), "four signs, never fewer"); assertFalse(r.judge(new FlowBoard.EntryFlow(null, null, "RECOVERING"), false, 45).ok()); }
        assertEquals(8, FlowRule.values().length); for (var r : FlowRule.values()) assertTrue(ShadowTracker.isCrewCopy(r.strategy()), r + " is in no total of the normal trades");
    }

    static ShadowTracker.Shadow trade(FlowRule r, String config, double net, Map<String, Double> facts) { var s = FlowDataTest.pair(r.strategy(), net, facts); s.id = UUID.randomUUID(); s.status = "CLOSED"; s.version = r.version; s.configId = config; s.asTradedExit = 105; s.underlyingKey = I; s.direction = "CE"; return s; }
    @Test void otherSettingsAndVersionsAreOtherRecords() {
        var old = trade(FlowRule.THREE, null, -900, Map.of()); old.version = "flow-research-v2"; old.created = old.created.minusSeconds(86400); var closed = List.of(old, trade(FlowRule.THREE, "S-1", 500, Map.of()), trade(FlowRule.THREE, "S-2", 300, Map.of()), trade(FlowRule.THREE, "S-2", -100, Map.of()));
        var gone = new ShadowTracker.Sum(); gone.strategy = FlowRule.THREE.strategy(); gone.version = FlowRule.THREE.version; gone.configId = "S-1"; gone.trades = 2; gone.won = 1; gone.netInr = 50; gone.netR = .05; gone.from = T.minusSeconds(864000); gone.to = T;
        var r = FlowResearch.records(closed, List.of(gone)); assertEquals(3, r.size()); var one = r.stream().filter(x -> "S-1".equals(x.get("config"))).findFirst().orElseThrow(); assertEquals(3, one.get("trades")); assertEquals(550.0, (double) one.get("netInr"), 1e-9); assertEquals("2026-12-18", one.get("from")); assertEquals("2026-12-28", one.get("to"));
        assertEquals(1L, r.stream().filter(x -> FlowConfigs.BEFORE.equals(x.get("config"))).count()); assertEquals(50, gone.netInr, 1e-9, "reading changes nothing");
        assertEquals(2, ((Map<?, ?>) ((List<?>) FlowResearch.report(closed, "S-2").get("own")).get(0)).get("setups"), "only trades of the settings in force are compared");
    }
    @Test void onlyThePurchaseDiffers() {
        var t = Map.of("oppAt", 1.0); var rows = List.of(trade(FlowRule.DEPTH, "S", 400, t), trade(FlowRule.FRESH45, "S", 500, t), trade(FlowRule.DEPTH, "S", -300, Map.of("oppAt", 2.0)), trade(FlowRule.FRESH45, "S", 100, Map.of("oppAt", 3.0))); var p = (Map<?, ?>) FlowResearch.report(rows, "S").get("purchase");
        assertEquals(1, p.get("both")); assertEquals(.4, (double) p.get("bookR"), 1e-9); assertEquals(.5, (double) p.get("bestR"), 1e-9); assertEquals(1, p.get("onlyBook")); assertEquals(1, p.get("onlyBest"));
    }
    @Test void theSettingsHaveALastingName() {
        var j = new FlowDataTest.Kept(); var c = new FlowConfigs(j); String a = c.use("trade age 45", T); assertEquals(a, c.use("trade age 45", T)); assertEquals(1, j.saves); String b = c.use("trade age 30", T.plusSeconds(86400)); assertNotEquals(a, b); var again = new FlowConfigs(j); assertEquals(a, again.use("trade age 45", T.plusSeconds(172800))); var v = again.view(); assertEquals(2, v.size()); assertEquals("2026-12-28", v.get(a).get("from")); assertEquals("2026-12-30", v.get(a).get("to"));
    }
    @Test void moneyAtStakeIsCountedAndResultsAreNotAdded() {
        var a = trade(FlowRule.THREE, "S", 0, Map.of()); var b = trade(FlowRule.FIVE, "S", 0, Map.of()); a.optionKey = b.optionKey = "O"; b.direction = "PE"; var x = FlowResearch.exposure(List.of(a, b), 100000, 50000.0); var total = (Map<?, ?>) x.get("total"); assertEquals(2, total.get("trades")); assertEquals(20000.0, (double) total.get("money"), 1e-9); assertEquals(2000.0, (double) total.get("risk"), 1e-9); assertEquals(2, ((Map<?, ?>) x.get("strategies")).size()); assertEquals(2, ((Map<?, ?>) x.get("sides")).size()); assertEquals(1L, x.get("sameOption")); assertFalse(x.toString().contains("net"), "no profit or loss in here");
    }
    @Test void onlyWatchedAndVerifiedResultsAreLearnedFrom() {
        assertTrue(ShadowTracker.trainable(trade(FlowRule.THREE, "S", 500, Map.of())));
        List<java.util.function.Consumer<ShadowTracker.Shadow>> bad = List.of(s -> s.exitStale = true, s -> s.pnlKnown = false, s -> s.asTradedKnown = false, s -> s.borrowedPremium = true, s -> s.overBudget = true, s -> s.unseenSeconds = 61, s -> s.outcome = "Not observed", s -> s.status = "OPEN", s -> s.asTradedExit = 0, s -> s.asTradedPnlInr = Double.NaN); for (var b : bad) { var s = trade(FlowRule.THREE, "S", 500, Map.of()); b.accept(s); assertFalse(ShadowTracker.trainable(s)); }
    }
    @Test void experimentsNeverPushOutRealRecords() {
        var t = new ShadowTracker(new MarketTickService(new CandleAggregator()), new NoJournal()); var p = new TradePlanner.Plan(true, "", "O", OrbSetup.Dir.CE, 100, 90, 120, 75, 1, .5, 100, 80, 140, 20, T); t.track(UUID.randomUUID(), "X", "O", I, "NIFTY", p, com.marketai.ai.AiTrader.SCALP); for (int i = 0; i < 3; i++) t.track(UUID.randomUUID(), "X", "O", I, "NIFTY", p, FlowRule.THREE.strategy());
        assertEquals(4, t.openTrades().size()); t.configLast("S-9"); assertEquals("S-9", t.openTrades().get(3).configId); assertTrue(t.archived().isEmpty());
        for (int i = 0; i < 2996; i++) t.track(UUID.randomUUID(), "X", "O", I, "NIFTY", p, FlowRule.THREE.strategy()); for (var s : t.openTrades()) { s.status = "CLOSED"; s.pnlKnown = s.asTradedKnown = true; s.asTradedPnlInr = 75; s.version = "v"; s.closed = s.created.plusSeconds(60); }
        t.track(UUID.randomUUID(), "X", "O", I, "NIFTY", p, FlowRule.THREE.strategy()); t.track(UUID.randomUUID(), "X", "O", I, "NIFTY", p, FlowRule.THREE.strategy()); assertEquals(1L, t.closedAll().stream().filter(s -> com.marketai.ai.AiTrader.SCALP.equals(s.strategy)).count(), "the normal trade is the oldest and stays");
        var sums = t.archived(); assertEquals(1, sums.size()); assertEquals(2, sums.get(0).trades); assertEquals(150, sums.get(0).netInr, 1e-9);
    }
}
