package com.marketai.flow;

import com.marketai.market.*;
import com.marketai.strategy.ShadowTracker;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.*;

import static com.marketai.flow.FlowTest.at;
import static org.junit.jupiter.api.Assertions.*;

/** A broken price line, a quiet market, and what the running numbers may still say afterwards. */
class FlowBreakTest {
    static final String FUT = "NSE_FO|1", IDX = "NSE_INDEX|Nifty 50"; static final Instant T = at(11, 0, 0);
    /** One second of a normal market: the index moves, the future trades 50 to buyers. Volume is the day's running total, as the feed sends it. */
    static void second(FlowTracker f, Instant t, long volume, boolean future) { f.onTick(FlowTest.tick(IDX, 25000, 0, 0, 0, t)); if (future) { double p = 100 + (volume % 5000) * .001; f.onTick(FlowTest.tick(FUT, p, p - .05, p, volume, t)); } }
    static FlowTracker ready() { var f = new FlowTracker(null); for (int i = 0; i <= 300; i++) second(f, T.plusSeconds(i), 1000 + i * 50L, true); assertNull(f.quality(FUT, T.plusSeconds(300)).problem()); return f; }
    static final Instant END = T.plusSeconds(300); static final long V = 1000 + 300 * 50L;

    @Test void interruptionsOf5To60Seconds() {
        for (boolean cut : new boolean[]{true, false}) for (int gone : new int[]{5, 10, 15, 30, 60}) {
            var f = ready(); if (cut) { f.lineDown(END); assertEquals("LINE_DOWN", f.quality(FUT, END.plusSeconds(1)).problem()); assertNull(f.recent(FUT, 1, END.plusSeconds(1))); }
            var back = END.plusSeconds(gone); double before = f.stats(FUT, END).observed(); second(f, back, V + 90_000, true); var q = f.quality(FUT, back); boolean reset = gone >= (cut ? 10 : 15); String what = (cut ? "cut " : "silent ") + gone;
            if (reset) { assertEquals("RECOVERING", q.problem(), what); assertEquals(0L, q.warmSeconds(), what); assertEquals(90_000, f.stats(FUT, back).missed(), 1e-9, what); assertEquals(before, f.stats(FUT, back).observed(), 1e-9, "no artificial spike: " + what); assertNull(f.recent(FUT, 1, back), what); }
            else { assertEquals(0, f.stats(FUT, back).missed(), 1e-9, what); if (cut) { assertEquals(90_000, f.stats(FUT, back).unknown(), 1e-9, "a short loss has no side: " + what); assertEquals("LOW_CLASSIFICATION", q.problem(), "and the known share says so: " + what); } }
        }
    }
    @Test void bothLimitsCanBeSet() {
        for (int limit : new int[]{10, 12, 15}) { var f = ready(); f.limits(limit, 15, 60, 45); f.lineDown(END); second(f, END.plusSeconds(limit - 1), V + 50, true); assertNotEquals("RECOVERING", f.quality(FUT, END.plusSeconds(limit - 1)).problem()); f = ready(); f.limits(limit, 15, 60, 45); f.lineDown(END); second(f, END.plusSeconds(limit), V + 50, true); assertEquals("RECOVERING", f.quality(FUT, END.plusSeconds(limit)).problem()); }
        var f = ready(); f.limits(1, 999, 1, 1); var m = f.line(END); assertEquals(5, m.get("breakSeconds")); assertEquals(60, m.get("silentSeconds")); assertEquals(10, m.get("tradeSeconds"));
    }
    @Test void aQuietMarketIsNotABreak() {
        var f = ready(); for (int i = 1; i <= 40; i++) second(f, END.plusSeconds(i), V, false); // the index moves on, the future does not
        assertEquals("QUIET_FEED", f.quality(FUT, END.plusSeconds(40)).problem()); assertEquals(0, f.line(END.plusSeconds(40)).get("breaks")); second(f, END.plusSeconds(41), V + 500, true); var q = f.quality(FUT, END.plusSeconds(41));
        assertNull(q.problem(), "nothing was lost, so nothing starts again: " + q.problem()); assertEquals(0, f.stats(FUT, END.plusSeconds(41)).missed(), 1e-9); assertTrue(q.warmSeconds() > 300);
        f = ready(); for (int i = 1; i <= 61; i++) second(f, END.plusSeconds(i), V, false); second(f, END.plusSeconds(62), V + 500, true); assertEquals("RECOVERING", f.quality(FUT, END.plusSeconds(62)).problem(), "a minute without any update of this contract is more than quiet");
    }
    @Test void recoveryNeedsTheFullWarmUpAgain() {
        var f = ready(); f.lineDown(END); var back = END.plusSeconds(20); f.onTick(FlowTest.tick(IDX, 25000, 0, 0, 0, back)); assertEquals("RECOVERING", f.quality(FUT, back).problem(), "the line is back, the future was not heard yet"); assertNull(f.recent(FUT, 1, back));
        long v = V + 5000; for (int i = 0; i <= 179; i++) { second(f, back.plusSeconds(i), v + i * 50L, true); assertEquals("RECOVERING", f.quality(FUT, back.plusSeconds(i)).problem()); }
        second(f, back.plusSeconds(180), v + 180 * 50L, true); var q = f.quality(FUT, back.plusSeconds(180)); assertNull(q.problem()); assertFalse(q.recovering()); assertEquals(1.0, q.classified(), 1e-9); assertEquals(9000, q.volume(), 1e-9, "only what was traded since");
        assertEquals(1, f.line(back.plusSeconds(180)).get("breaks")); assertEquals(20L, f.line(back).get("seconds")); assertEquals(true, f.line(back).get("cut"));
    }
    @Test void aLowerTotalAfterABreakIsTakenAsTheNewStart() {
        var f = ready(); f.lineDown(END); second(f, END.plusSeconds(30), 400, true); second(f, END.plusSeconds(31), 450, true); assertEquals(0, f.stats(FUT, END.plusSeconds(31)).missed(), 1e-9); assertEquals(300 * 50 + 50, f.stats(FUT, END.plusSeconds(31)).observed(), 1e-9);
        f = ready(); second(f, END.plusSeconds(1), 400, true); assertEquals(300 * 50, f.stats(FUT, END.plusSeconds(1)).observed(), 1e-9, "without a break it is only a late update");
    }
    @Test void freshPricesWithOldTradesAreNoConfirmation() {
        var f = ready(); for (int i = 1; i <= 45; i++) second(f, END.plusSeconds(i), V, true); // price and quote move on, nothing is traded
        assertNull(f.quality(FUT, END.plusSeconds(45)).problem()); for (int i = 46; i <= 50; i++) second(f, END.plusSeconds(i), V, true); var q = f.quality(FUT, END.plusSeconds(50)); assertEquals(0L, q.ageSeconds()); assertEquals(50L, q.tradeAge()); assertEquals("STALE_TRADES", q.problem());
    }
    @Test void aPriceThatArrivesDuringTheLookIsNotStale() {
        var f = ready(); var began = END.minusMillis(300); assertNull(f.quality(FUT, began).problem()); assertTrue(f.recent(FUT, 1, began) > .9); assertNull(f.quality(FUT, END.minusSeconds(4)).problem()); assertNotNull(f.quality(FUT, END.minusSeconds(60)).problem(), "a minute off is a wrong clock");
    }
    @Test void theConnectionTellsTheNumbersItself() {
        var ticks = new MarketTickService(new CandleAggregator()); var f = new FlowTracker(ticks); assertFalse(ticks.line().up()); ticks.onLine(true, null); assertTrue(ticks.line().up()); assertFalse(f.isDown());
        ticks.onLine(false, "closed 1006"); assertTrue(f.isDown()); var m = ticks.line().view(); assertEquals("closed 1006", m.get("why")); assertEquals(1, m.get("drops")); assertNotNull(m.get("downAt")); ticks.onLine(false, "again"); assertEquals(1, ticks.line().view().get("drops"), "told twice, counted once");
        ticks.onLine(true, null); assertEquals(1, ticks.line().view().get("returns")); assertTrue(f.isDown(), "connected again, but no price yet"); ticks.onTick(FlowTest.tick(IDX, 25000, 0, 0, 0, Instant.now())); assertFalse(f.isDown());
    }

    static FlowBoard.EntryFlow e(int up, int down, int n, Double d1, Double d5) { return FlowDataTest.e(up, down, n, d1, d5); }
    @Test void missingMinutesAreNeverAConfirmation() {
        var no5 = e(3, 0, 5, .3, null); assertTrue(FlowRule.THREE.judge(no5, false).ok()); assertTrue(FlowRule.degraded(no5), "let through, but marked as weaker"); var v = FlowRule.FIVE.judge(no5, false); assertEquals("DELTA_5M_UNKNOWN", v.code()); assertTrue(v.missing()); assertEquals("not known", v.seen());
        v = FlowRule.FIVE.judge(e(3, 0, 5, .3, .05), false); assertEquals("DELTA_5M_NOT_CONFIRMING", v.code()); assertFalse(v.missing()); assertEquals("+5%", v.seen()); assertEquals("above +10%", v.need()); assertTrue(FlowRule.FIVE.judge(e(3, 0, 5, .3, .2), false).ok()); assertTrue(FlowRule.FIVE.judge(e(0, 3, 5, -.3, -.2), true).ok());
        v = FlowRule.THREE.judge(e(4, 0, 5, null, .2), false); assertEquals("DELTA_UNKNOWN", v.code()); assertTrue(v.missing()); assertTrue(FlowRule.STRICT.judge(e(4, 0, 5, null, null), false).ok(), "the baseline is unchanged");
        for (var r : FlowRule.values()) { assertTrue(r.judge(null, false).missing()); v = r.judge(new FlowBoard.EntryFlow(null, null, "WARMING_UP"), false); assertEquals("WARMING_UP", v.code()); assertTrue(v.missing()); }
    }
    @Test void missingDataAndDisagreementAreToldApart() {
        var v = FlowRule.STRICT.judge(e(3, 0, 4, .3, .3), false); assertTrue(v.missing(), "the fifth sign could have made it four"); v = FlowRule.STRICT.judge(e(3, 1, 5, .3, .3), false); assertFalse(v.missing()); assertEquals("3 agree, 1 disagree, 1 undecided, 0 not available", v.seen()); assertEquals("4 agree", v.need());
    }
    @Test void rulesDecideWithoutEachOther() {
        var session = FlowDataTest.named(1, 3, 5); var rolling = FlowDataTest.named(4, 0, 5); var x = new FlowBoard.EntryFlow(session, .4, null, .4, null, rolling, null, null, null);
        assertTrue(FlowRule.ROLLING.judge(x, false).ok(), "the last minutes turned up"); assertFalse(FlowRule.STRICT.judge(x, false).ok()); assertFalse(FlowRule.THREE.judge(x, false).ok()); assertTrue(FlowRule.ROLLING.judge(e(5, 0, 5, .4, .4), false).missing(), "without its own numbers it knows nothing");
        var three = e(3, 0, 5, .3, .2); assertFalse(FlowRule.STRICT.judge(three, false).ok()); assertTrue(FlowRule.THREE.judge(three, false).ok());
        var names = new HashSet<String>(); var versions = new HashSet<String>(); for (var r : FlowRule.values()) { assertTrue(names.add(r.strategy())); assertEquals(r, FlowRule.of(r.strategy())); if (r != FlowRule.STRICT) { assertTrue(FlowResearch.research(r.strategy())); assertTrue(versions.add(FlowResearch.version(r.strategy()))); assertTrue(ShadowTracker.isCrewCopy(r.strategy()) || com.marketai.ai.AiTrader.isIdea(r.strategy()), "never a normal trade"); } }
    }
    @Test void aSignalIsNotKeptForAWarmUpItCannotOutlive() {
        var t = at(12, 0, 0); assertTrue(FlowRetry.hopeless(warm("WARMING_UP", 60), t, t)); assertFalse(FlowRetry.hopeless(warm("WARMING_UP", 100), t, t)); assertTrue(FlowRetry.hopeless(warm("RECOVERING", 100), t, t.plusSeconds(20)), "the window does not move with the asking"); assertFalse(FlowRetry.hopeless(warm("STALE_BOOK", 0), t, t)); assertFalse(FlowRetry.hopeless(null, t, t));
    }
    static FlowBoard.EntryFlow warm(String problem, long seconds) { return new FlowBoard.EntryFlow(null, null, problem, null, new FlowTracker.Quality(problem, null, 0, 0, 0, seconds, 0L, 0, null, false, 0, 0, 45)); }

    @Test void countsAreKeptAsLongAsAskedFor() {
        var j = new FlowDataTest.Kept(); var s = new FlowStats(j, 3); for (int d = 0; d < 5; d++) { var t = at(11, 0, 0).plusSeconds(86400L * d); s.refused(FlowStats.Stage.SIGNS, "3 of 5", "NIFTY", "DELTA_NOT_CONFIRMING", "+4%", "above +10%", t); s.end(FlowStats.End.NO_SIGNS, "3 of 5", "NIFTY", t); s.retry(FlowStats.Retry.KEPT, "4 of 5", "NIFTY", t); s.save(); }
        var last = at(11, 0, 0).plusSeconds(86400L * 4); var h = new FlowStats(j, 3).history(90, last); assertEquals(3, ((List<?>) h.get("days")).size()); assertEquals(3, h.get("keepDays")); assertEquals(3, ((List<?>) h.get("refused")).size()); var r = (Map<?, ?>) ((List<?>) h.get("refused")).get(0); assertEquals("+4%", r.get("seen")); assertEquals("above +10%", r.get("need")); assertEquals("2027-01-01", r.get("day")); assertEquals(3, ((List<?>) h.get("ends")).size()); assertEquals(3, ((List<?>) h.get("retries")).size());
        assertEquals(1, ((List<?>) new FlowStats(j, 3).history(1, last).get("days")).size()); assertEquals(4, j.db.size(), "three days and their list: older ones are gone");
    }
    @Test void theCountsOfTheFirstVersionAreTakenOver() {
        var j = new FlowDataTest.Kept(); var t = at(11, 0, 0); j.save("flow-stats", Map.of("2026-12-28", Map.of("totals", Map.of("setups", 4), "stages", Map.of("SIGNS|4 of 5|NIFTY|only 3 of 5 signs agree", 4))));
        var s = new FlowStats(j); s.total("setups", t); s.save(); var m = new FlowStats(j).today(t); assertEquals(5, ((Number) m.get("setups")).intValue()); assertEquals(1, ((List<?>) m.get("stages")).size()); assertFalse(j.db.containsKey("flow-stats"));
    }
}
