package com.marketai.board;

import com.marketai.ai.AiTrader;
import com.marketai.broker.ExecutionLedger;
import com.marketai.strategy.*;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** One list of suggestions and trades: unknown stays unknown, real and paper are never mixed up, and results come from the same rows. */
class SuggestionBoardTest {
    static final Instant T = Instant.parse("2026-12-28T05:30:00Z");
    static ShadowTracker.Shadow trade(String strategy, boolean open, Double net) {
        var s = new ShadowTracker.Shadow(); s.id = UUID.randomUUID(); s.strategy = strategy; s.symbol = "NIFTY 24500 CE 29 DEC 26"; s.underlyingSymbol = "NIFTY"; s.optionKey = "NSE_FO|1"; s.direction = "CE"; s.created = T; s.entry = 100; s.premiumStop = 90; s.premiumTarget = 120; s.quantity = 75; s.riskScale = 1; s.why = "because";
        s.status = open ? "OPEN" : "CLOSED"; if (!open) { s.closed = T.plusSeconds(600); s.outcome = "Target"; if (net != null) { s.asTradedKnown = true; s.asTradedPnlInr = net; s.asTradedExit = 110; s.asTradedOutcome = "Target"; } } return s;
    }
    static List<Map<String, Object>> rows(List<ShadowTracker.Shadow> l, List<ExecutionLedger.Order> orders, List<SkipTracker.Look> looks) { return SuggestionBoard.rows(new SuggestionBoard.Sources(l, List.of(), id -> orders, looks, List.of(), k -> null, k -> null, 50000.0, Map.of("t", 100.0, "u", 119.0))); }

    @Test void testsWithExactlyTheSameTradesAreOneLine() {
        String pre = com.marketai.flow.FlowResearch.PREFIX; var l = new ArrayList<ShadowTracker.Shadow>(); int n = 0;
        for (String s : List.of("FOUR_OF_FIVE_15S", "FOUR_OF_FIVE_30S", "FOUR_OF_FIVE_45S")) { var a = trade(pre + s, false, 500.0); a.created = T.plusSeconds(n++); var b = trade(pre + s, false, -300.0); b.created = T.plusSeconds(600 - n); l.add(n == 2 ? b : a); l.add(n == 2 ? a : b); }
        l.add(trade(pre + "FLOW_MOMENTUM", false, 500.0)); l.add(trade(AiTrader.FLOW_SCALP, false, 500.0));
        var p = SuggestionBoard.performance(rows(l, List.of(), List.of())); assertEquals(5, p.size(), "nothing is thrown away"); var lead = p.stream().filter(m -> m.get("same") != null).toList(); assertEquals(1, lead.size()); assertEquals(List.of(pre + "FOUR_OF_FIVE_15S", pre + "FOUR_OF_FIVE_30S", pre + "FOUR_OF_FIVE_45S"), lead.get(0).get("same")); assertEquals(2, p.stream().filter(m -> lead.get(0).get("id").equals(m.get("joinedTo"))).toList().size());
        l.get(2).asTradedPnlInr = 501; p = SuggestionBoard.performance(rows(l, List.of(), List.of())); assertEquals(2, ((List<?>) p.stream().filter(m -> m.get("same") != null).findFirst().orElseThrow().get("same")).size(), "one result differs, so that test stands alone");
        l.get(4).created = T.plusSeconds(120); p = SuggestionBoard.performance(rows(l, List.of(), List.of())); assertTrue(p.stream().noneMatch(m -> m.get("same") != null), "bought at another moment");
    }

    @Test void unknownValuesStayEmpty() {
        var m = rows(List.of(trade(AiTrader.SCALP, true, null)), List.of(), List.of()).get(0);
        for (String k : List.of("current", "unrealised", "realised", "mlProbability", "score", "lots", "regime", "slippage", "exitReason")) assertNull(m.get(k), k);
        assertEquals(750.0, m.get("risk")); assertEquals(1500.0, m.get("reward")); assertEquals(2.0, m.get("rr")); assertEquals(7500.0, m.get("required")); assertEquals(24500.0, m.get("strike")); assertEquals("29 DEC 26", m.get("expiry")); assertEquals(75, m.get("simOpen")); assertEquals(75, m.get("recommended")); assertNull(m.get("open"), "nothing was bought at the broker"); assertNull(m.get("bought")); assertEquals("PAPER", m.get("mode")); assertNull(m.get("available"), "older trade: not recorded"); assertEquals(50000.0, m.get("availableNow"));
        assertNull(rows(List.of(trade(AiTrader.SCALP, false, null)), List.of(), List.of()).get(0).get("realised"), "a result without a checked price is not zero");
    }

    static ExecutionLedger.Order order(String tag, String side, int qty, String broker, String status, int filled, double average) { return new ExecutionLedger.Order(tag, "c", "NSE_FO|1", side, qty, broker, status, filled, average, "d", "ENTRY"); }
    static Map<String, Object> live(ShadowTracker.Shadow s, ExecutionLedger.Order... o) { return rows(List.of(s), List.of(o), List.of()).get(0); }

    @Test void theModeIsWhatWasMeantAndNotWhatWasFilled() {
        for (String status : List.of("open", "rejected", "cancelled")) { var m = live(trade("Breakout", true, null), order("t", "BUY", 75, "b", status, 0, 0)); assertEquals("LIVE", m.get("mode"), status); assertEquals("ORDER", m.get("kind")); assertEquals(0, m.get("bought")); assertEquals(0, m.get("open")); assertNull(m.get("realised")); }
        assertEquals("PENDING", live(trade("Breakout", true, null), order("t", "BUY", 75, "b", "open", 0, 0)).get("status")); assertEquals("REJECTED", live(trade("Breakout", true, null), order("t", "BUY", 75, "b", "rejected", 0, 0)).get("status")); assertEquals("NOT_FILLED", live(trade("Breakout", true, null), order("t", "BUY", 75, "b", "cancelled", 0, 0)).get("status"));
        var waiting = trade("Breakout", true, null); waiting.intent = "LIVE"; assertEquals("LIVE", rows(List.of(waiting), List.of(), List.of()).get(0).get("mode")); assertEquals("SUGGESTION", rows(List.of(waiting), List.of(), List.of()).get(0).get("kind"));
        assertEquals("SHADOW", rows(List.of(trade(AiTrader.LAB_VWAP, true, null)), List.of(), List.of()).get(0).get("mode")); assertTrue(rows(List.of(trade(AiTrader.CREW_SKIP_PREFIX + "Scout: x", true, null)), List.of(), List.of()).isEmpty());
    }

    @Test void brokerQuantitiesAndMoneyComeFromFillsOnly() {
        var part = live(trade("Breakout", true, null), order("t", "BUY", 75, "b", "open", 25, 101)); assertEquals("EXECUTED", part.get("kind")); assertEquals(25, part.get("bought")); assertEquals(25, part.get("open")); assertEquals(75, part.get("recommended")); assertEquals(75, part.get("simOpen")); assertEquals("Buy open 25 of 75", part.get("order")); assertEquals(25.0, (double) part.get("slippage"), 1e-9, "one rupee worse on 25"); assertNull(part.get("realised"));
        // the paper copy has ended, the real position has not: nothing may look sold
        var held = live(trade("Breakout", false, 500.0), order("t", "BUY", 75, "b", "complete", 75, 100), order("u", "SELL", 75, "c", "cancelled", 0, 0)); assertEquals("OPEN", held.get("status")); assertEquals(75, held.get("open")); assertEquals(0, held.get("sold")); assertNull(held.get("realised")); assertEquals(500.0, held.get("simResult"));
        var sold = live(trade("Breakout", false, 500.0), order("t", "BUY", 75, "b", "complete", 75, 100), order("u", "SELL", 50, "c", "complete", 50, 118), order("u", "SELL", 25, "d", "complete", 25, 121)); assertEquals("CLOSED", sold.get("status")); assertEquals(0, sold.get("open")); assertEquals(18 * 50 + 21 * 25.0, (double) sold.get("gross"), 1e-6); assertTrue((double) sold.get("realised") < (double) sold.get("gross")); assertEquals("WON", sold.get("result")); assertEquals("Upstox fills, charges estimated", sold.get("resultFrom")); assertEquals(50 - 50.0, (double) sold.get("slippage"), 1e-6, "one worse on 50, two better on 25");
        var silent = live(trade("Breakout", true, null), order("t", "BUY", 75, "", "SUBMITTING", 0, 0)); assertNull(silent.get("open"), "no answer from Upstox: unknown, not zero"); assertEquals("UNCONFIRMED", silent.get("status"));
        assertNull(live(trade("Breakout", true, null), order("zz", "BUY", 75, "b", "complete", 75, 100)).get("slippage"), "without the expected price there is no slippage");
    }

    @Test void anUnseenPaperExitIsNotASale() { var s = trade(AiTrader.SCALP, false, null); s.outcome = "Not observed"; var m = rows(List.of(s), List.of(), List.of()).get(0); assertNull(m.get("simSold")); assertNull(m.get("simOpen")); assertEquals("NO_RESULT", m.get("status")); }

    @Test void theRiskDecisionIsTheRecordedOne() {
        var s = trade(AiTrader.SCALP, true, null); assertEquals("NOT_EVALUATED", rows(List.of(s), List.of(), List.of()).get(0).get("riskEngine"), "missing is never approved");
        for (String d : List.of("APPROVED", "REJECTED", "PENDING")) { s.riskStatus = d; s.riskReason = "r"; var m = rows(List.of(s), List.of(), List.of()).get(0); assertEquals(d, m.get("riskEngine")); assertEquals("r", m.get("riskReason")); }
        var big = trade(AiTrader.SCALP_BIG, true, null); big.riskScale = 0.4; assertEquals("SHADOW_ONLY", rows(List.of(big), List.of(), List.of()).get(0).get("riskEngine"));
        var l = new SkipTracker.Look(); l.at = T; l.symbol = "NIFTY"; l.decision = "REJECTED"; l.code = "safety check: RISK/costs: too much"; l.reason = "a break"; var m = rows(List.of(), List.of(), List.of(l)).get(0); assertEquals("REJECTED", m.get("riskEngine")); assertEquals(l.code, m.get("rejectReason"));
    }

    @Test void overBudgetTradesStayOutOfTheResults() {
        var a = trade(AiTrader.SCALP, false, 500.0); var b = trade(AiTrader.SCALP, false, -900.0); b.riskScale = 0.3; b.overBudget = true; var x = trade(AiTrader.SCALP, false, 400.0); x.intent = "PAPER"; a.intent = "PAPER"; b.intent = "PAPER";
        var p = SuggestionBoard.performance(rows(List.of(a, b, x), List.of(), List.of())).get(0); assertEquals(2, p.get("finished")); assertEquals(900.0, (double) p.get("net"), 1e-9); assertEquals(1, p.get("overBudget")); assertEquals(-900.0, (double) p.get("overBudgetNet"), 1e-9);
    }

    @Test void gainToRiskBeforeAndAfterCharges() {
        var x = RiskReward.of(120, 110, 140, 100, 100, 100); assertEquals(1000, x.risk(), 1e-9); assertEquals(2000, x.reward(), 1e-9); assertEquals(2, x.ratio(), 1e-9); assertEquals(1100, x.netRisk(), 1e-9); assertEquals(1900, x.netReward(), 1e-9); assertEquals(1.727, x.netRatio(), 1e-3);
        assertNull(RiskReward.of(120, 125, 140, 100, 1, 1).ratio()); assertNull(RiskReward.of(120, 110, 119, 100, 1, 1).netRatio()); assertNotNull(RiskReward.of(120, 110, 120.5, 100, 100, 100).problem(), "charges eat the gain"); assertNull(RiskReward.of(120, 110, 120.5, 100, 100, 100).netRatio());
    }

    @Test void everyTradeShowsLotsEntryStopTargetAndExit() {
        var a = trade(AiTrader.SCALP, false, 500.0); a.lots = 1; var b = trade(AiTrader.SCALP, true, null); b.overBudget = true; var look = new SkipTracker.Look(); look.at = T; look.symbol = "NIFTY"; look.decision = "SKIP";
        var l = SuggestionBoard.trades(rows(List.of(a, b), List.of(), List.of(look)), 10); assertEquals(2, l.size(), "a skipped look is not a trade"); var m = l.stream().filter(x -> "CLOSED".equals(x.get("status"))).findFirst().orElseThrow();
        assertEquals(1, m.get("lots")); assertEquals(75, m.get("quantity")); assertEquals(100.0, m.get("entry")); assertEquals(90.0, m.get("stop")); assertEquals(120.0, m.get("target")); assertEquals(110.0, m.get("current")); assertEquals("Target", m.get("ended")); assertEquals(500.0, m.get("realised"));
        var o = l.stream().filter(x -> "OPEN".equals(x.get("status"))).findFirst().orElseThrow(); assertNull(o.get("lots"), "older record without lots or contract"); assertNull(o.get("current")); assertEquals(true, o.get("overBudget")); assertEquals(1, SuggestionBoard.trades(rows(List.of(a, b), List.of(), List.of()), 1).size());
    }

    @Test void theDayIsSplitInFourParts() {
        assertEquals(List.of("09:15 to 11:30", "11:30 to 13:30", "13:30 to 14:45", "13:30 to 14:45", "After 14:45"), java.util.stream.Stream.of("03:50", "06:00", "08:00", "09:15", "09:16").map(x -> SuggestionBoard.timeOfDay(java.time.Instant.parse("2026-12-29T" + x + ":00Z"))).toList());
    }

    @Test void expiryDaysAndNormalDaysHaveTheirOwnResults() {
        var a = trade(AiTrader.SCALP, false, 500.0); a.indexExpiry = true; var b = trade(AiTrader.SCALP, false, -300.0); b.indexExpiry = false; var c = trade(AiTrader.SCALP, false, 200.0);
        var p = SuggestionBoard.performance(rows(List.of(a, b, c), List.of(), List.of())); assertEquals(1, p.size(), "still one line: the label is no new rule version"); assertEquals(3, p.get(0).get("finished"));
        @SuppressWarnings("unchecked") var days = (List<Map<String, Object>>) p.get(0).get("byDay"); assertEquals(List.of("Expiry day", "Normal day", "Not known"), days.stream().map(m -> m.get("name")).toList(), "older trades stay unknown"); assertEquals(500.0, (double) days.get(0).get("net"), 1e-9); assertEquals(-300.0, (double) days.get(1).get("net"), 1e-9);
    }

    @Test void versionsModesAndBreakevenAreKeptApart() {
        var a = trade(AiTrader.SCALP, false, 500.0); a.version = "v1"; var b = trade(AiTrader.SCALP, false, 20.0); b.version = "v2"; var c = trade(AiTrader.SCALP, false, -400.0); c.version = "v2"; var d = trade(AiTrader.SCALP, false, 600.0); d.version = "v2"; var e = trade(AiTrader.SCALP, true, null); e.version = "v2"; e.intent = "LIVE";
        var p = SuggestionBoard.performance(rows(List.of(a, b, c, d, e), List.of(), List.of())); assertEquals(2, p.size(), "one line for paper, one for real: versions are not new lines"); var pp = p.stream().filter(m -> "PAPER".equals(m.get("mode"))).findFirst().orElseThrow(); assertEquals(4, pp.get("finished")); assertEquals(2, pp.get("versions"));
        @SuppressWarnings("unchecked") var v2 = ((List<Map<String, Object>>) pp.get("byVersion")).stream().filter(m -> "v2".equals(m.get("name"))).findFirst().orElseThrow();
        assertEquals(1, v2.get("won")); assertEquals(1, v2.get("lost")); assertEquals(1, v2.get("even"), "20 rupees on a risk of 750"); assertEquals(50.0, (double) v2.get("winRate"), 1e-9, "breakeven is in neither side"); var open = p.stream().filter(m -> "LIVE".equals(m.get("mode"))).findFirst().orElseThrow(); assertEquals(0, open.get("trades")); assertEquals(1, open.get("suggestions"));
    }

    @Test void repeatedWaitsAreOneLine() {
        var l = new ArrayList<SkipTracker.Look>(); for (int i = 0; i < 4; i++) { var x = new SkipTracker.Look(); x.at = T.plusSeconds(i == 3 ? 4000 : 60L * i); x.symbol = "SENSEX"; x.decision = "WAIT_CALL"; x.reason = "r"; l.add(x); }
        var r = rows(List.of(), List.of(), l); assertEquals(2, r.size()); assertEquals(3, r.get(1).get("times")); assertEquals("WAIT", r.get(0).get("action")); assertNull(r.get(0).get("entry")); assertEquals(2, SuggestionBoard.performance(r).get(0).get("suggestions"), "one per line, not one per look"); assertEquals(4, SuggestionBoard.performance(r).get(0).get("looks")); assertEquals(2, SuggestionBoard.performance(r).get(0).get("waiting")); assertEquals(0, SuggestionBoard.performance(r).get(0).get("trades"));
    }

    @Test void aGoodSetupThatWasStoppedSaysWhatStoppedIt() {
        var x = new SkipTracker.Look(); x.at = T; x.symbol = "NIFTY"; x.decision = "REJECTED"; x.code = "EXTENDED: price is already 3.9x the normal range from its EMA21"; x.reason = "LOCAL breakout put: a level broke";
        var r = rows(List.of(), List.of(), List.of(x)).get(0); assertEquals("Price is already 3.9x the normal range from its EMA21", r.get("rejectReason")); assertEquals("LOCAL breakout put: a level broke", r.get("entryReason"));
        x.code = "net option reward/risk below 1.0"; assertEquals("Net option reward/risk below 1.0", rows(List.of(), List.of(), List.of(x)).get(0).get("rejectReason"));
    }

    @Test void anOptionThatWasAlreadySoldNoLongerMovesWithItsPrice() {
        var s = trade(AiTrader.SCALP, true, null); s.liveBid = 492.9; s.livePnlInr = 276; var m = rows(List.of(s), List.of(), List.of()).get(0); assertEquals(276.0, m.get("unrealised")); assertEquals(492.9, m.get("current")); assertNull(m.get("exitReason"));
        s.asTradedKnown = true; s.asTradedOutcome = "Premium stop"; s.asTradedExit = 437.7; s.asTradedPnlInr = -826; m = rows(List.of(s), List.of(), List.of()).get(0);
        assertEquals("OPEN", m.get("status"), "the index is still followed"); assertEquals(-826.0, m.get("unrealised")); assertEquals(437.7, m.get("current")); assertTrue(String.valueOf(m.get("exitReason")).startsWith("Already sold: premium stop"));
    }

    @Test void aSkipShowsItsNumbers() {
        var x = new SkipTracker.Look(); x.at = T; x.symbol = "SENSEX"; x.decision = "SKIP"; x.code = "LOW_ROOM"; x.family = ScalpFamily.PULLBACK; x.reason = "old words"; x.room = Room.of(true, 82000, 82100, 81950, "today's low", 50, 1.3, 1.8);
        var r = rows(List.of(), List.of(), List.of(x)).get(0); assertEquals(x.room, r.get("room")); assertTrue(String.valueOf(r.get("rejectReason")).endsWith("put: not enough room: 50 points to gain against 100 at risk (0.50, needs 1.30)"), String.valueOf(r.get("rejectReason")));
    }

    @Test void resultsPerStrategy() {
        var a = trade(AiTrader.SCALP, false, 500.0); var b = trade(AiTrader.SCALP, false, -300.0); b.closed = T.plusSeconds(900); var c = trade(AiTrader.SCALP, false, -100.0); c.closed = T.plusSeconds(1200); var d = trade(AiTrader.SCALP, false, null); var p = SuggestionBoard.performance(rows(List.of(a, b, c, d), List.of(), List.of())).get(0);
        assertEquals(4, p.get("trades")); assertEquals(3, p.get("finished"), "without a checked price a trade has no result"); assertEquals(1, p.get("won")); assertEquals(100.0, (double) p.get("net"), 1e-9); assertEquals(1.25, (double) p.get("profitFactor"), 1e-9); assertEquals(400.0, (double) p.get("drawdown"), 1e-9); assertTrue((double) p.get("gross") > 100.0); assertEquals(15.0, (double) p.get("minutes"), 1e-9);
        assertNull(SuggestionBoard.performance(rows(List.of(trade(AiTrader.LAB_EMA, true, null)), List.of(), List.of())).get(0).get("winRate"));
    }

    @Test void newPaperTestsAreCountedNowhereElse() { for (String s : List.of(AiTrader.LAB_VWAP, AiTrader.LAB_EMA)) { assertTrue(ShadowTracker.isCrewCopy(s)); assertTrue(AiTrader.isIdea(s)); assertFalse(s.startsWith(AiTrader.SCALP)); } }
}
