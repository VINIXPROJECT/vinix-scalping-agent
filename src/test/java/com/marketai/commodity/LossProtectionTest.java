package com.marketai.commodity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** The daily losing-trade limit per commodity, the new-setup rule after a stop, all-in costs and the lab's opportunity counting. */
class LossProtectionTest {
    static final Instant NOW = Instant.parse("2026-12-30T14:00:00Z"); // 19:30 IST
    static final CommoditySpec ZINC = CommoditySpec.of("ZINC");

    static PaperTrade lost(String id, int side, Instant closed) {
        var t = new PaperTrade(); t.id = id; t.commodity = "ZINC"; t.name = "Zinc Mini"; t.contractKey = "MCX_FO|1"; t.side = side; t.lots = 1; t.perPoint = 1000; t.status = "CLOSED"; t.openedAt = closed.minusSeconds(1200); t.closedAt = closed;
        t.entry = 365; t.initialStop = t.stop = side > 0 ? 364 : 366; t.netInr = -1000.0; t.grossInr = -950.0; t.costsInr = 50.0; t.exitReason = "Stop hit"; t.exitQuality = "VERIFIED"; t.riskInr = 1000; return t;
    }
    static CommodityConfig k() { var k = new CommodityConfig(); k.portfolioCooldownMinutes = 30; return k; }
    static Check named(List<Check> l, String name) { return l.stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow(); }
    static List<Check> admit(List<PaperTrade> all, int side, Instant origin, Instant now) { return CommodityPortfolio.check(k(), all, ZINC, "MCX_FO|1", side, origin, 363, side > 0 ? 362 : 364, 0.6, 1000, 30_000.0, now).checks(); }

    @Test void twoLossesInBothDirectionsCloseTheCommodityForTheDay() {
        var all = new ArrayList<>(List.of(lost("C1", 1, NOW.minusSeconds(14_400)), lost("C2", -1, NOW.minusSeconds(10_800))));
        assertEquals(2, CommodityPortfolio.lossesToday(all, "ZINC", NOW));
        for (int side : new int[]{1, -1}) { var c = named(admit(all, side, NOW.minusSeconds(900), NOW), "Commodity losses today"); assertFalse(c.passed(), c.text()); assertTrue(c.text().contains("buys and sells together")); }
        assertEquals(0, CommodityPortfolio.lossesToday(all, "GOLD", NOW), "another commodity is not blocked");
        var oneLoss = List.of(lost("C1", 1, NOW.minusSeconds(14_400))); assertTrue(named(admit(oneLoss, -1, NOW.minusSeconds(900), NOW), "Commodity losses today").passed(), "one loss: the other direction may still trade");
    }
    @Test void theLimitStartsAgainTheNextTradingDay() {
        var all = List.of(lost("C1", 1, NOW.minusSeconds(14_400)), lost("C2", -1, NOW.minusSeconds(10_800)));
        var tomorrow = Instant.parse("2026-12-31T04:00:00Z"); assertEquals(0, CommodityPortfolio.lossesToday(all, "ZINC", tomorrow)); assertTrue(named(admit(all, 1, tomorrow.minusSeconds(900), tomorrow), "Commodity losses today").passed());
    }
    @Test void theLimitSurvivesARestart() throws Exception {
        var s = new CommodityDesk.State(); s.trades.add(lost("C1", 1, NOW.minusSeconds(14_400))); s.trades.add(lost("C2", -1, NOW.minusSeconds(10_800)));
        var json = new ObjectMapper().registerModule(new JavaTimeModule()); var back = json.readValue(json.writeValueAsString(s), CommodityDesk.State.class);
        assertEquals(2, CommodityPortfolio.lossesToday(back.trades, "ZINC", NOW), "counted from the saved trades, so a restart changes nothing");
    }
    @Test void anUnknownResultCountsAsALoss() { var t = lost("C1", 1, NOW.minusSeconds(600)); t.netInr = null; var u = lost("C2", 1, NOW.minusSeconds(300)); assertEquals(2, CommodityPortfolio.lossesToday(List.of(t, u), "ZINC", NOW)); }

    @Test void afterAStopTheNextSetupMustBeNewInEitherDirection() {
        var stop = NOW.minusSeconds(3600); var all = List.of(lost("C1", 1, stop));
        assertFalse(named(admit(all, -1, stop.minusSeconds(900), NOW), "Portfolio fresh setup").passed(), "a sell from a cross before the buy's stop is the old setup");
        assertTrue(named(admit(all, -1, stop.plusSeconds(900), NOW), "Portfolio fresh setup").passed(), "a cross after the stop is new");
        assertFalse(named(admit(all, -1, null, NOW), "Portfolio fresh setup").passed(), "no known origin: no");
    }
    @Test void openTradesAreStillManagedWhenEntriesAreBlocked() {
        var open = lost("C3", 1, NOW); open.status = "OPEN"; open.closedAt = null; open.netInr = null; open.last = 365.5; open.best = 365.5; open.target = 368;
        TradeManager.candle(open, 365.5, 368.2, 365.4, 368, NOW.plusSeconds(900), k(), ZINC); assertFalse(open.open(), "the target still closes it"); assertEquals("Target reached", open.exitReason);
    }

    @Test void costsAreAllInAndTheSpreadIsNotAddedTwice() {
        var k = new CommodityConfig(); var nat = CommoditySpec.of("NATGAS"); double entry = 260, stop = 259.5; var c = Risk.trade(nat, k, 1, entry, stop, entry + 3 * (entry - stop)); var costs = named(c, "Costs");
        double charges = Risk.directionalCosts(nat, k, 1, entry, stop), slip = k.slippageTicks * nat.tick() * nat.perPoint(), share = (charges + slip) / ((entry - stop) * nat.perPoint());
        assertEquals(share <= 0.25, costs.passed(), costs.text()); assertTrue(costs.text().contains("expected slippage at the stop")); assertEquals(0.25, k.maxCostShare);
        assertEquals(Risk.loss(nat, k, 1, entry, stop), (entry - stop) * nat.perPoint() + slip + Risk.directionalCosts(nat, k, 1, entry, stop - slip / nat.perPoint()), 1e-6, "the loss at the stop holds the slippage once");
    }

    static PaperTrade lab(String id, String plan, String commodity, int side, Instant at, double net, Instant closed) {
        var t = new PaperTrade(); t.id = id; t.configId = plan; t.commodity = commodity; t.contractKey = commodity + "|1"; t.side = side; t.signalAt = at; t.openedAt = at.plusSeconds(10); t.closedAt = closed; t.status = "CLOSED"; t.netInr = net; t.grossInr = net; t.costsInr = 0.0; t.riskInr = 1000; t.exitQuality = "VERIFIED"; t.version = Plan.VERSION; t.facts = Map.of(); return t;
    }
    @Test void copiesOfOneMomentAreOneOpportunityAndThePickIgnoresTheResult() {
        var a = NOW.minusSeconds(7200); var l = new ArrayList<PaperTrade>();
        l.add(lab("L1", "ema50-cross.BUY.5m.2R", "ZINC", 1, a, -900, a.plusSeconds(1800))); l.add(lab("L2", "ema50-cross.BUY.15m.2R", "ZINC", 1, a.plusSeconds(300), 2500, a.plusSeconds(3000))); l.add(lab("L3", "vwap.BUY.5m.2R", "ZINC", 1, a.plusSeconds(600), -700, a.plusSeconds(1500)));
        l.add(lab("L4", "ema50-cross.SELL.5m.2R", "ZINC", -1, a.plusSeconds(600), 400, a.plusSeconds(2000))); l.add(lab("L5", "ema50-cross.BUY.5m.2R", "GOLD", 1, a, 300, a.plusSeconds(900)));
        var g = Opportunities.group(l); assertEquals(3, g.size(), "zinc buys within 15 minutes, the zinc sell, the gold buy"); assertEquals(5, (int) Opportunities.summary(l, Map.of(), 2).get("executions"));
        var pick = Opportunities.portfolio(g, Map.of(), 2); assertTrue(pick.stream().anyMatch(t -> t.id.equals("L1")), "the first one opened is taken, though L2 made money"); assertFalse(pick.stream().anyMatch(t -> t.id.equals("L2")));
        assertFalse(pick.stream().anyMatch(t -> t.id.equals("L4")), "one position per commodity: the zinc buy was still open"); assertEquals(2, pick.size());
        assertEquals(3, Opportunities.effective(l), "the honest sample size");
        var later = lab("L6", "ema50-cross.BUY.5m.2R", "ZINC", 1, a.plusSeconds(3600), 100, a.plusSeconds(4000)); l.add(later); assertEquals(4, Opportunities.group(l).size(), "an hour later is a new opportunity");
    }
    @Test void filtersAreMatchedWithTheirBaseline() {
        var a = NOW.minusSeconds(86_400 * 3); var l = new ArrayList<PaperTrade>(); var base = "ema50-cross.BUY.15m.2R"; var v = base + "+regime=on";
        for (int i = 0; i < 40; i++) { var at = a.plusSeconds(3600L * i); boolean win = i % 4 == 0; l.add(lab("B" + i, base, "ZINC", 1, at, win ? 2000 : -1000, at.plusSeconds(1800))); if (win || i % 3 == 0) l.add(lab("V" + i, v, "ZINC", 1, at, win ? 2000 : -1000, at.plusSeconds(1800))); }
        var plans = List.of(Plan.parse(base), Plan.parse(v)); var f = Opportunities.filters(l, plans); assertEquals(1, f.size()); var x = f.get(0);
        int kept = (int) x.get("kept"), avoided = (int) x.get("lossesAvoided"), missed = (int) x.get("winsMissed"); assertEquals(40, (int) x.get("baselineTrades")); assertEquals(40, kept + (int) x.get("dropped")); assertEquals(0, missed, "every win was kept");
        assertEquals(1000.0 * avoided, (double) x.get("lossAvoidedInr"), 1e-6); assertTrue((double) x.get("incrementalPerTrade") > 0); assertTrue(String.valueOf(x.get("verdict")).contains("not proven"));
        var few = Opportunities.filters(l.subList(0, 10), plans).get(0); assertTrue(String.valueOf(few.get("verdict")).startsWith("Not enough evidence"));
    }
}
