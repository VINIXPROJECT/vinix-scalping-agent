package com.marketai.strategy;

import com.marketai.ai.*;
import com.marketai.domain.MarketTick;
import com.marketai.market.*;
import com.marketai.phase4.*;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Exit rules on trial, exits that never wait for an AI, and errors that are seen. */
class ExitTrialsTest {
    static final ExitTrials.Policy P = new ExitTrials.Policy("x", .7, 1.2, .4, true);
    @Test void breakevenPaysTheCosts() {
        double move = ExitTrials.breakevenMove(120, 75, .3, .5, "NSE_FO|1"); double exit = 120 + move * .5 - .15; // sold at the bid, the gap was paid
        double net = (120 + move * .5 - .3 - 2 * ExitTrials.SLIP * 120 - 120) * 75 - com.marketai.audit.CostModel.forKey("NSE_FO|1").roundTrip(120, 120 + move * .5, 75); assertEquals(0, net, .5, "nothing won, nothing lost"); assertTrue(move > 1.5 && exit > 120);
        assertTrue(ExitTrials.breakevenMove(120, 75, .3, .5, "NSE_FO|1") > ExitTrials.breakevenMove(120, 750, .3, .5, "NSE_FO|1"), "fixed charges weigh less on more units"); assertTrue(Double.isNaN(ExitTrials.breakevenMove(120, 75, -1, .5, "k"))); assertTrue(Double.isNaN(ExitTrials.breakevenMove(120, 75, .3, 0, "k")));
    }
    @Test void theStopOnlyMovesTheTradesWay() {
        for (boolean up : new boolean[]{true, false}) for (var p : ExitTrials.ALL) { int s = up ? 1 : -1; double last = 100 - s * 10; for (double g = 0; g <= 30; g += .25) { double at = ExitTrials.stop(p, up, 100, 100 - s * 10, 100 + s * g, 3); assertTrue(s * (at - last) >= -1e-9, p.id() + " at " + g); assertTrue(s * (at - (100 + s * g)) < 0, "never beyond the best price"); last = at; } }
        assertEquals(90, ExitTrials.stop(P, true, 100, 90, 106.9, 3), 1e-9); assertEquals(103, ExitTrials.stop(P, true, 100, 90, 107, 3), 1e-9, "entry plus costs"); assertEquals(97, ExitTrials.stop(P, false, 100, 110, 93, 3), 1e-9); assertEquals(108, ExitTrials.stop(P, true, 100, 90, 112, 3), 1e-9); assertEquals(90, ExitTrials.stop(P, true, 100, 90, 107, 6.5), 1e-9, "costs are nearly the whole gain: no stop that sells at a loss"); assertEquals(90, ExitTrials.stop(P, true, 100, 90, 107, Double.NaN), 1e-9); assertEquals(90, ExitTrials.stop(P, true, 100, 90, Double.NaN, 3), 1e-9);
        for (double best : new double[]{95, 105, 110, 114, 115, 130}) assertEquals(ExitPolicy.trailedStop(true, 100, 90, best), ExitTrials.stop(ExitTrials.BASE, true, 100, 90, best, 3), 1e-9, "the present rule is the baseline, unchanged"); assertEquals(19, ExitTrials.ALL.size());
    }

    static MarketTick tick(String k, double p, double bid, double ask) { var n = Instant.now(); return new MarketTick(k, BigDecimal.valueOf(p), BigDecimal.valueOf(bid), BigDecimal.valueOf(ask), 500, 500, 1000, 0, BigDecimal.ZERO, BigDecimal.ZERO, n, n); }
    static final String I = "NSE_INDEX|Nifty 50";
    static TradePlanner.Plan plan(String key) { return new TradePlanner.Plan(true, "", key, OrbSetup.Dir.CE, 120, 110, 150, 75, 1, .5, 100, 80, 140, 20, Instant.now().plusSeconds(3600)); }
    static ShadowTracker tracker(MarketTickService ticks) { return new ShadowTracker(ticks, new NoJournal()); }
    @Test void eachRuleClosesOnTheSamePurchase() {
        var ticks = new MarketTickService(new CandleAggregator()); ticks.onTick(tick(I, 100, 0, 0)); ticks.onTick(tick("O", 120, 119.7, 120)); var t = tracker(ticks); t.track(UUID.randomUUID(), "X", "O", I, "NIFTY", plan("O"), AiTrader.LAB_RULES); t.exitTrialsLast(); var s = t.openTrades().get(0); assertTrue(s.exitTrials); assertEquals(.3, s.spreadAtEntry, 1e-9);
        ticks.onTick(tick("O", 132, 131.7, 132)); s.bestUnderlying = 125; assertFalse(t.trials(s, 125, true)); assertNull(s.exits); ticks.onTick(tick("O", 129, 128.7, 129)); assertTrue(t.trials(s, 118, true)); // best 1.25 of the risk, back to 0.9
        assertEquals(128.7, 120 + (s.exits.get("exit-b7-t11-g3") * 750 + com.marketai.audit.CostModel.forKey("O").roundTrip(120, 128.7, 75)) / 75, 1e-6); assertTrue(s.exits.containsKey("exit-b10-t12-g3")); assertFalse(s.exits.containsKey("exit-b7-t15-g3"), "only breakeven so far"); assertFalse(s.exits.containsKey("exit-v1")); int n = s.exits.size(); double was = s.exits.get("exit-b7-t11-g3");
        ticks.onTick(tick("O", 119, 118.7, 119)); assertTrue(t.trials(s, 99, true)); assertTrue(s.exits.size() > n); assertTrue(s.exits.containsKey("exit-v1")); assertEquals(was, s.exits.get("exit-b7-t11-g3"), 1e-9, "closed once"); s.asTradedOutcome = "Premium stop"; assertFalse(t.trials(s, 50, true), "the trade itself has ended");
    }
    /** No AI, no model, nothing configured: stop and target still end the trade, and one broken trade does not keep the next one from its stop. */
    @Test void exitsNeedNobodyAndOneBadTradeStopsNoOther() {
        var ticks = new MarketTickService(new CandleAggregator()); ticks.onTick(tick(I, 100, 0, 0)); ticks.onTick(tick("O", 120, 119.7, 120)); var t = tracker(ticks); t.track(UUID.randomUUID(), "BAD", "O", "NSE_INDEX|Gone", "GONE", plan("O"), AiTrader.SCALP); t.openTrades().get(0).timeStop = null; t.track(UUID.randomUUID(), "X", "O", I, "NIFTY", plan("O"), AiTrader.SCALP); t.track(UUID.randomUUID(), "Y", "O", I, "NIFTY", plan("O"), AiTrader.SCALP); t.openTrades().get(2).underlyingStop = 60;
        ticks.onTick(tick(I, 79, 0, 0)); ticks.onTick(tick("O", 109, 108.7, 109)); t.update(); assertTrue(t.closedAll().stream().anyMatch(s -> "X".equals(s.symbol) && "Stop".equals(s.outcome))); var v = t.health.view(Instant.now(), true).get(0); assertEquals("Paper exits", v.get("part")); assertEquals("FAILING", v.get("state")); assertEquals("BAD", v.get("instrument")); assertNotNull(v.get("reason"));
        t.openTrades().stream().filter(s -> "BAD".equals(s.symbol)).findFirst().orElseThrow().timeStop = Instant.now().plusSeconds(60); ticks.onTick(tick(I, 141, 0, 0)); t.update(); v = t.health.view(Instant.now(), true).get(0); assertEquals("OK", v.get("state"), "recovers by itself"); assertEquals(1, v.get("failuresToday"));
    }
    @Test void mandatoryExitsDoNotReadAnyAi() throws Exception {
        for (String f : List.of("broker/ExecutionLedger.java", "broker/ExitPlan.java", "broker/ExitSchedule.java")) { var p = Path.of("src/main/java/com/marketai/" + f); if (Files.exists(p)) { String s = Files.readString(p); for (String no : List.of("marketai.ai.", "AiTrader", "LocalLearning", "CrewBrain", "ExitWatch")) assertFalse(s.contains(no), f + " reads " + no); } }
        String s = Files.readString(Path.of("src/main/java/com/marketai/strategy/ShadowTracker.java")).replace("\r\n", "\n"); int a = s.indexOf("public synchronized void update()"), b = s.indexOf("\n    }\n", a); for (String no : List.of("crewCall", "LocalLearning", "ExitWatch", "estimate(")) assertFalse(s.substring(a, b).contains(no));
        for (String f : List.of("ai/ExitWatch.java", "crew/Executioner.java")) assertFalse(Files.readString(Path.of("src/main/java/com/marketai/" + f)).contains("RuntimeException ignored"), f + " hides an error");
    }
    @Test void errorsAreCountedAndLoggedOnceAMinute() {
        var h = new RunHealth(60); var t = Instant.parse("2026-12-30T06:00:00Z"); h.ok("A", 5, t); for (int i = 0; i < 12; i++) h.fail("A", "NIFTY", "step", new IllegalStateException("no price"), t.plusSeconds(5 * i)); var v = h.view(t.plusSeconds(56), true).get(0); assertEquals(12, v.get("failuresToday")); assertEquals("IllegalStateException: no price", v.get("reason")); assertEquals(t.toString(), v.get("lastOk")); assertEquals("FAILING", v.get("state"));
        assertEquals(1, written(h)); h.fail("A", "SENSEX", "step", new IllegalStateException("no price"), t.plusSeconds(56)); assertEquals(2, written(h), "another contract"); h.fail("A", "NIFTY", "step", new NullPointerException(), t.plusSeconds(57)); assertEquals(3, written(h), "another kind of error"); h.fail("A", "NIFTY", "step", new IllegalStateException("no price"), t.plusSeconds(61)); assertEquals(4, written(h));
        h.ok("A", 5, t.plusSeconds(70)); assertEquals("OK", h.view(t.plusSeconds(71), true).get(0).get("state")); assertEquals("LATE", h.view(t.plusSeconds(200), true).get(0).get("state")); assertEquals("OK", h.view(t.plusSeconds(200), false).get(0).get("state"), "at night nothing is late");
    }
    private static int written(RunHealth h) { try { var f = RunHealth.class.getDeclaredField("written"); f.setAccessible(true); return f.getInt(h); } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); } }

    static ShadowTracker.Shadow done(int i, int days, double r, Map<String, Double> exits) { var s = new ShadowTracker.Shadow(); s.id = UUID.randomUUID(); s.status = "CLOSED"; s.outcome = "Stop"; s.strategy = AiTrader.LAB_RULES; s.version = RuleTrials.VERSION; s.created = Instant.parse("2026-12-01T05:00:00Z").plusSeconds(86400L * (i * days / 100) + i); s.closed = s.created.plusSeconds(300); s.direction = "CE"; s.underlyingSymbol = "NIFTY"; s.entry = 100; s.premiumStop = 90; s.quantity = 100; s.pnlKnown = s.asTradedKnown = true; s.asTradedExit = 100; s.asTradedPnlInr = r * 1000; s.exitTrials = true; s.exits = exits; s.underlyingEntry = 100; s.underlyingStop = 90; s.bestUnderlying = 103; s.worstUnderlying = 90; s.r = r; s.family = "BREAKOUT"; return s; }
    @Test void aNewExitRuleMustHoldOnLaterTrades() {
        var good = new ArrayList<ShadowTracker.Shadow>(); var early = new ArrayList<ShadowTracker.Shadow>(); for (int i = 0; i < 100; i++) { double r = i % 3 == 0 ? -1 : .5; good.add(done(i, 20, r, Map.of("exit-b7-t11-g3", r + .3 + (i % 2) * .1))); early.add(done(i, 20, r, i < 60 ? Map.of("exit-b7-t11-g3", r + .5) : Map.of("exit-b7-t11-g3", r - .1))); }
        var a = ExitTrials.report(good); assertEquals("exit-b7-t11-g3", a.get("best")); assertEquals(true, a.get("holds")); assertEquals(40, a.get("laterTrades")); var b = ExitTrials.report(early); assertEquals("exit-b7-t11-g3", b.get("best")); assertEquals(false, b.get("holds"), "good only on the trades it was chosen on"); assertNull(ExitTrials.report(good.subList(0, 49)).get("best"), "too few to choose at all"); var x = (Map<?, ?>) a.get("excursion"); assertEquals(.3, (double) x.get("mfeR"), 1e-9); assertEquals(1.0, (double) x.get("maeR"), 1e-9);
        var row = ((List<?>) a.get("rows")).stream().map(z -> (Map<?, ?>) z).filter(z -> "exit-b7-t11-g3".equals(z.get("id"))).findFirst().orElseThrow(); assertEquals(true, row.get("preliminary"));
    }
    @Test void theFirstGateIsNotEnoughForRealPositions() {
        var l = new ArrayList<ShadowTracker.Shadow>(); for (int i = 0; i < 60; i++) { var s = done(i, 40, 0, null); s.strategy = AiTrader.SCALP; s.trailTracked = s.trailPnlKnown = true; s.rTrail = .2; s.pnlInr = 0; s.trailPnlInr = 150 + i % 3 * 50; l.add(s); } assertTrue(ExitPolicy.evidence(l, "scalper").proven()); assertTrue(ExitPolicy.approved(l, "scalper")); assertFalse(ExitPolicy.approved(l.subList(0, 25), "scalper"), "twenty trades open the first gate only"); assertTrue(ExitPolicy.evidence(l.subList(0, 25), "scalper").proven()); for (int i = 36; i < 60; i++) l.get(i).trailPnlInr = -20; assertFalse(ExitPolicy.approved(l, "scalper")); assertFalse(ExitPolicy.approved(l, "rules"));
    }
    @Test void ruleSetsAreComparedOnTheSamePurchases() {
        var l = new ArrayList<ShadowTracker.Shadow>(); double[] r = {1, -1, .5, -1}; for (int i = 0; i < 4; i++) { var s = done(i, 1, r[i], null); s.facts = new HashMap<>(Map.of("set:now", 1.0, "set:v3", i < 2 ? 1.0 : 0.0, "set:min65", i == 0 ? 1.0 : 0.0)); l.add(s); } l.get(3).bestUnderlying = 108; var old = done(5, 1, 9, null); old.version = "other"; old.facts = Map.of("set:now", 1.0); l.add(old);
        var rows = (List<?>) RuleTrials.report(l).get("rows"); assertEquals(LocalRules.ALL.size(), rows.size()); var now = (Map<?, ?>) rows.get(0); assertEquals(4, now.get("trades")); assertEquals(-.5, (double) now.get("netR"), 1e-9); assertEquals(.75, (double) now.get("profitFactor"), 1e-9); assertEquals(25.0, (double) now.get("falseBreakPct"), 1e-9, "one never got going, the other had most of its risk in front first"); assertEquals(1.5, (double) now.get("drawdownR"), 1e-9);
        var v3 = (Map<?, ?>) rows.get(1); assertEquals(2, v3.get("trades")); assertEquals(1.0, (double) v3.get("avoidedLossR"), 1e-9); assertEquals(.5, (double) v3.get("missedGainR"), 1e-9); assertEquals(1, v3.get("missedWins")); assertTrue(ShadowTracker.isCrewCopy(AiTrader.LAB_RULES), "in no total of the normal trades");
    }
}
