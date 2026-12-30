package com.marketai.strategy;

import com.marketai.ai.AiTrader;
import com.marketai.flow.FlowResearch;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Many test copies must never push the day's own trades out of the list that results and daily rules are worked out from. */
class LatestTradesTest {
    static final Instant NOW = Instant.parse("2026-12-30T06:12:00Z");
    static ShadowTracker.Shadow t(String strategy, Instant at, String status, double net) { var s = new ShadowTracker.Shadow(); s.id = UUID.randomUUID(); s.strategy = strategy; s.created = at; s.closed = "OPEN".equals(status) ? null : at.plusSeconds(300); s.status = status; s.outcome = "Stop"; s.asTradedKnown = true; s.asTradedPnlInr = net; s.pnlKnown = true; s.pnlInr = net; return s; }

    @Test void copiesDoNotPushOutTheTradesOfTheDay() {
        var all = new ArrayList<ShadowTracker.Shadow>(); for (int i = 0; i < 80; i++) all.add(t(AiTrader.SCALP, NOW.minus(Duration.ofDays(3)).plusSeconds(i), "CLOSED", 1));
        ShadowTracker.Shadow lost = t(AiTrader.SCALP, NOW.minusSeconds(5700), "CLOSED", -592), real = t(AiTrader.EXPIRY_LIVE_PREFIX + "x", NOW.minusSeconds(5600), "CLOSED", -900), open = t(FlowResearch.THREE, NOW.minusSeconds(5500), "OPEN", 0); all.addAll(List.of(lost, real, open));
        for (int i = 0; i < 300; i++) all.add(t(i % 2 == 0 ? FlowResearch.THREE : AiTrader.LAB_RULES, NOW.minusSeconds(3000 - i), "CLOSED", 311));
        var won = t(AiTrader.SCALP, NOW.minusSeconds(100), "CLOSED", 587); all.add(won);
        var l = ShadowTracker.latest(all, NOW); assertTrue(l.contains(lost) && l.contains(real) && l.contains(open) && l.contains(won)); assertTrue(l.get(0) == won, "newest first");
        assertEquals(-5.0, l.stream().filter(s -> AiTrader.SCALP.equals(s.strategy) && s.created.isAfter(NOW.minusSeconds(86400))).mapToDouble(s -> s.asTradedPnlInr).sum(), 1e-9);
        assertTrue(ExpiryLive.lostToday(l, AiTrader.EXPIRY_LIVE_PREFIX, LocalDate.of(2026, 12, 30)), "the stop after a loss still sees it"); assertTrue(l.size() < 120, "and the list stays short: " + l.size());
    }
    static ShadowTracker.Shadow lab(String strategy, String option, double entry, Instant at, double net) { var s = t(strategy, at, "CLOSED", net); s.optionKey = option; s.symbol = option; s.entry = entry; s.quantity = 30; return s; }
    @Test void aLabPurchaseCountsOnceHoweverManyRulesMadeIt() {
        var at = NOW.minusSeconds(1800); var all = new ArrayList<ShadowTracker.Shadow>(); for (int i = 0; i < 8; i++) all.add(lab(FlowResearch.PREFIX + "R" + i, "BN 63500 PE", 1091.85, at.plusSeconds(i / 4), 1076));
        var one = ShadowTracker.labOnce(all, NOW); assertEquals(1, one.get("purchases")); assertEquals(8, one.get("copies")); assertEquals(1076.0, (double) one.get("netInr"), 1e-6);
        all.add(lab(AiTrader.LAB_RULES, "N 25300 PE", 116.7, at, 587)); all.add(lab(FlowResearch.THREE, "N 25300 PE", 116.7, at, 737)); all.add(lab(FlowResearch.THREE, "N 25300 PE", 116.7, at.plusSeconds(600), -500)); all.add(lab(FlowResearch.THREE, "N 25300 PE", 118.8, at, -100));
        all.add(lab(AiTrader.FLOW_SCALP, "N 25300 PE", 116.7, at, 9999)); all.add(lab(AiTrader.SCALP, "N 25300 PE", 116.7, at, 9999)); all.add(lab(AiTrader.LAB_EMA, "N 25300 PE", 116.7, at, 9999)); all.add(lab(FlowResearch.THREE, "N 25300 PE", 116.7, at.minusSeconds(86400), 9999)); var open = lab(FlowResearch.THREE, "N 25300 PE", 116.7, at, 9999); open.status = "OPEN"; all.add(open);
        var m = ShadowTracker.labOnce(all, NOW); assertEquals(4, m.get("purchases"), "another moment or another price is another purchase"); assertEquals(12, m.get("copies")); assertEquals(2, m.get("won")); assertEquals(2, m.get("lost")); assertEquals(1076.0 + 662 - 500 - 100, (double) m.get("netInr"), 1e-6, "the average of copies that ended differently");
        assertEquals(0, ShadowTracker.labOnce(List.of(), NOW).get("purchases"));
    }
    @Test void onlyComparisonsAreCopies() {
        for (String s : List.of(FlowResearch.THREE, FlowResearch.PAIR, AiTrader.LAB_RULES, AiTrader.COMPARE, AiTrader.CREW_SKIP_PREFIX + "x")) assertTrue(ShadowTracker.copy(s), s);
        for (String s : List.of(AiTrader.SCALP, AiTrader.FLOW_SCALP, AiTrader.LAB_VWAP, AiTrader.LAB_EMA, AiTrader.LAB_CROSS, AiTrader.EXPIRY_LIVE_PREFIX + "x")) assertFalse(ShadowTracker.copy(s), s); assertFalse(ShadowTracker.copy(null));
    }
}
