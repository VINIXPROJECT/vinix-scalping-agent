package com.marketai.flow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.audit.*;
import com.marketai.controller.NseOptionsController;
import com.marketai.market.*;
import com.marketai.phase4.NoJournal;
import com.marketai.strategy.ShadowTracker;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

import static com.marketai.flow.FlowTest.at;
import static org.junit.jupiter.api.Assertions.*;

/** The faults that left the order-flow scalper without a trade on 29 December, and what must stay forbidden while the data is missing. */
class FlowDataTest {
    static final String FUT = "BSE_FO|1", IDX = "BSE_INDEX|SENSEX";
    /** Updates every few seconds from start, all bought: 50 a time on top of what the day had before. Returns the last update's time. */
    static Instant run(FlowTracker f, Instant from, int seconds, int every, long before) {
        Instant t = from; for (int i = 0; i * every <= seconds; i++) { t = from.plusSeconds((long) i * every); double p = 100 + i * 0.05; f.onTick(FlowTest.tick(FUT, p, p - 0.05, p, before + i * 50L, t)); } return t;
    }

    @Test void aStartInTheMiddleOfTheDayIsReadyAfterTheWarmUp() {
        var f = new FlowTracker(null); var start = at(13, 40, 0); var early = run(f, start, 100, 5, 5_000_000); var q = f.quality(FUT, early);
        assertEquals("WARMING_UP", q.problem()); assertEquals(100L, q.warmSeconds()); assertTrue(q.warmUp() > .5 && q.warmUp() < .6);
        f = new FlowTracker(null); var t = run(f, start, 240, 5, 5_000_000); q = f.quality(FUT, t);
        assertNull(q.problem(), "millions were traded before the start, and that says nothing about now"); assertEquals(1.0, q.classified(), 1e-9); assertTrue(q.session() < .01, "the share of the whole day is still shown"); assertTrue(q.samples() >= 40); assertTrue(f.stats(FUT, t).known() < .01);
    }

    @Test void theLastMinuteIsKnownWithQuietUpdatesToo() {
        var f = new FlowTracker(null); var t = run(f, at(14, 0, 0), 240, 9, 1000); // no update falls into one exact five-second slot
        for (int s = 0; s < 9; s++) assertEquals(1.0, f.recent(FUT, 1, t.plusSeconds(s)), 1e-9, "after " + s + " seconds");
    }

    @Test void aBreakStartsTheWarmUpAgainAndThenItRecovers() {
        var f = new FlowTracker(null); var t = run(f, at(11, 0, 0), 300, 5, 1000); assertTrue(f.quality(FUT, t).ready());
        assertEquals("STALE_FEED", f.quality(FUT, t.plusSeconds(16)).problem()); var again = t.plusSeconds(200); long v = 1000 + 61 * 50 + 9000;
        var back = run(f, again, 60, 5, v); assertEquals("RECOVERING", f.quality(FUT, back).problem(), "a first start and a break are told apart"); assertTrue(f.quality(FUT, back).recovering()); assertNull(f.recent(FUT, 5, back), "never across a break");
        var ok = run(f, back.plusSeconds(5), 180, 5, v + 13 * 50); var q = f.quality(FUT, ok); assertNull(q.problem()); assertEquals(1.0, q.classified(), 1e-9, "what was traded during the break is not held against the minutes after it");
    }

    @Test void tooLittleToJudgeSaysWhy() {
        var f = new FlowTracker(null); assertEquals("NO_FEED", f.quality(FUT, at(10, 0, 0)).problem()); assertEquals("NO_FEED", f.quality(null, at(10, 0, 0)).problem());
        var t = at(10, 0, 0); for (int i = 0; i <= 240; i += 5) { t = at(10, 0, 0).plusSeconds(i); f.onTick(FlowTest.tick("NSE_INDEX|Nifty 50", 25000, 0, 0, 0, t)); if (i % 30 == 0) f.onTick(FlowTest.tick(FUT, 100 + i, 99 + i, 100 + i, 1000 + i, t)); } assertEquals("FEW_SAMPLES", f.quality(FUT, t).problem());
        f = new FlowTracker(null); t = at(10, 0, 0); for (int i = 0; i <= 60; i++) { t = at(10, 0, 0).plusSeconds(i * 5L); f.onTick(FlowTest.tick(FUT, 100, 99, 101, 1000, t)); } // prices, but no trades
        assertEquals("LOW_RECENT_VOLUME", f.quality(FUT, t).problem());
        assertEquals("NO_FEED", f.quality(FUT, t.plusSeconds(86400)).problem(), "yesterday never counts");
    }

    static List<Ohlcv> minutes(Instant end, int n, Set<Integer> without) {
        var out = new ArrayList<Ohlcv>(); for (int i = n; i >= 1; i--) if (!without.contains(i)) { double p = 100 + (n - i) * .02; out.add(new Ohlcv(end.minusSeconds(60L * i), p, p + .1, p - .1, p, 500, 0)); } return out;
    }
    @Test void quietMinutesAreNotLostData() {
        var now = at(14, 0, 5); var end = at(14, 0, 0);
        assertEquals(40, FlowBoard.quietMinutes(minutes(end, 40, Set.of(5, 6, 20)), now.minusSeconds(2), now).size()); assertEquals(36, FlowBoard.quietMinutes(minutes(end, 40, Set.of(5, 6, 7, 8)), now.minusSeconds(2), now).size(), "four in a row stay a hole");
        assertEquals("MISSING_CANDLES", com.marketai.signal.MarketDataQualityGuard.problem(FlowBoard.quietMinutes(minutes(end, 40, Set.of(5, 6, 7, 8)), now, now), true));
        assertEquals(39, FlowBoard.quietMinutes(minutes(end, 40, Set.of(1, 2)), now.minusSeconds(20), now).size(), "only minutes that were over when the candles were asked for"); assertEquals(38, FlowBoard.quietMinutes(minutes(end, 40, Set.of(1, 2)), now.minusSeconds(300), now).size(), "old candles are never made to look new");
    }

    /** The whole way for one index: app started in the afternoon, a hole of an hour in the morning candles. */
    @Test void theBoardAnswersAfterAMiddayStart() {
        var now = Instant.now(); var today = Candles.day(now); if (!Candles.day(now.minusSeconds(4000)).equals(today)) return; // just after midnight
        var ticks = new MarketTickService(new CandleAggregator()); var tracker = new FlowTracker(ticks); var futures = new HashMap<>(Map.of(IDX, FUT));
        var nse = new NseOptionsController(null, null, null) { @Override public synchronized List<Contract> catalog() { return List.of(); } @Override public Map<String, String> futures() { return futures; } };
        var end = Instant.ofEpochSecond(now.getEpochSecond() / 60 * 60); var bars = new ArrayList<>(minutes(end, 60, Set.of())); for (int i = 0; i < 8; i++) { var b = bars.get(i); bars.set(i, new Ohlcv(b.time(), b.open(), b.high(), b.low(), b.close(), 0, 0)); }
        var pack = new AuditData.Pack[]{new AuditData.Pack(bars, List.of(), now, now)};
        var data = new AuditData(null, null) { @Override public Pack get(String k, boolean d, int a) { return pack[0]; } @Override public Pack peek(String k) { return pack[0]; } };
        var board = new FlowBoard(nse, ticks, tracker, data, null, null, IDX, "", ""); assertEquals("NO_FEED", board.entryFlow(IDX, now).problem());
        for (int i = 0; i <= 120; i++) { double p = 101 + i * .02; ticks.onTick(FlowTest.tick(FUT, p, p - .05, p, 9_000_000 + i * 50L, now.minusSeconds(240 - i * 2L))); }
        assertEquals("STALE_BOOK", board.entryFlow(IDX, now).problem()); ticks.onBook(FUT, 100, 3000, 1000, 100); var later = Instant.now();
        var e = board.entryFlow(IDX, later); assertNull(e.problem(), String.valueOf(e.problem())); assertNull(FlowScalper.entryBlocker(e, false)); assertNull(FlowScalper.threeBlocker(e, false)); assertNotNull(FlowScalper.threeBlocker(e, true)); assertEquals(1.0, e.recentDelta(), 1e-9);
        assertNull(board.entryFlow(IDX, later.minusSeconds(3)).problem(), "prices that came in while it was looking are newer, not stale"); var row = board.quality(later).get(0); assertEquals("SENSEX", row.get("symbol")); assertNull(row.get("problem")); assertEquals(5, (int) row.get("up") + (int) row.get("down") + (int) row.get("undecided") + (int) row.get("missing"));
        var stale = board.entryFlow(IDX, later.plusSeconds(20)); assertEquals("STALE_FUTURE", stale.problem()); assertNull(stale.flow(), "no signs at all, so nothing can be taken as a yes");
        futures.clear(); assertEquals("NO_FUTURE", board.entryFlow(IDX, later).problem()); assertEquals("NO_FUTURE", board.quality(later).get(0).get("problem"));
    }

    static FlowBoard.EntryFlow e(int up, int down, int n, Double d1, Double d5) { return new FlowBoard.EntryFlow(named(up, down, n), d1, null, d5, null); }
    static FlowSigns.Flow named(int up, int down, int n) { var names = FlowSigns.read(new FlowSigns.Input(110, 100.0, 100.0, 60.0, 500.0, 1000, 20.0)).signs().stream().map(FlowSigns.Sign::name).toList(); var l = new ArrayList<FlowSigns.Sign>(); int[] order = {0, 2, 4, 1, 3}; for (int i = 0; i < n; i++) l.add(new FlowSigns.Sign(names.get(order[i]), i < up ? 1 : i < up + down ? -1 : 0)); return new FlowSigns.Flow(Integer.compare(up, down), up, down, l); }
    @Test void threeOfFiveNeedsMoreThanThreeSigns() {
        assertNull(FlowScalper.threeBlocker(e(3, 0, 5, .3, .1), false)); assertNull(FlowScalper.threeBlocker(e(0, 3, 5, -.3, null), true)); assertNotNull(FlowScalper.entryBlocker(e(3, 0, 5, .3, .1), false), "the strict rule still needs four");
        assertEquals("DELTA_NOT_CONFIRMING", FlowScalper.threeBlocker(e(3, 0, 5, .05, .1), false)); assertEquals("DELTA_NOT_CONFIRMING", FlowScalper.threeBlocker(e(3, 0, 5, -.3, .1), false)); assertEquals("DELTA_UNKNOWN", FlowScalper.threeBlocker(e(3, 0, 5, null, .1), false));
        assertEquals("DELTA_5M_AGAINST", FlowScalper.threeBlocker(e(3, 0, 5, .3, -.2), false)); assertEquals("2 signs disagree", FlowScalper.threeBlocker(e(3, 2, 5, .3, .1), false)); assertEquals("only 2 of 5 signs agree", FlowScalper.threeBlocker(e(2, 0, 5, .3, .1), false));
        var one = new FlowSigns.Flow(1, 3, 0, List.of(new FlowSigns.Sign("a", 1), new FlowSigns.Sign("b", 1), new FlowSigns.Sign("c", 1))); assertEquals("INSUFFICIENT_FLOW_GROUPS", FlowScalper.threeBlocker(new FlowBoard.EntryFlow(one, .3, null), false));
    }
    @Test void missingDataIsNeverAYes() {
        for (boolean put : new boolean[]{false, true}) {
            assertFalse(FlowScalper.three(null, put)); assertNotNull(FlowScalper.entryBlocker(null, put));
            for (String p : List.of("WARMING_UP", "STALE_BOOK", "MISSING_CANDLES")) { var x = new FlowBoard.EntryFlow(null, null, p); assertEquals(p, FlowScalper.threeBlocker(x, put)); assertEquals(p, FlowScalper.entryBlocker(x, put)); assertTrue(FlowScalper.temporary(p)); }
            assertFalse(FlowScalper.three(new FlowBoard.EntryFlow(null, 1.0, null), put));
        }
        assertFalse(FlowScalper.temporary("only 3 of 5 signs agree")); assertFalse(FlowScalper.temporary(null)); assertFalse(FlowScalper.temporary("DELTA_NOT_CONFIRMING"));
    }
    @Test void itFindsItsOwnTradesWithoutASetup() {
        var t = at(11, 0, 0); var f = named(3, 0, 5); var a = new FlowResearch.Point(t, 100, .3, f); var b = new FlowResearch.Point(t.plusSeconds(60), 101, .3, f);
        assertEquals(new FlowResearch.Idea("THREE_OF_FIVE", false), FlowResearch.three(a, b, e(3, 0, 5, .3, .1), 1)); assertNull(FlowResearch.three(b, a, e(3, 0, 5, .3, .1), 1)); assertNull(FlowResearch.three(a, new FlowResearch.Point(t.plusSeconds(60), 100.1, .3, f), e(3, 0, 5, .3, .1), 1), "the index must move too");
        assertNull(FlowResearch.three(a, b, new FlowBoard.EntryFlow(null, null, "WARMING_UP"), 1)); assertNull(FlowResearch.three(a, new FlowResearch.Point(t.plusSeconds(400), 101, .3, f), e(3, 0, 5, .3, .1), 1), "an old look is no comparison");
        var r = FlowResearch.risk(new FlowResearch.Idea("THREE_OF_FIVE", false), b, a, 1, List.of(), false); assertEquals(1.6, (r.target() - 101) / (101 - r.stop()), 1e-9); assertTrue(FlowResearch.research(FlowResearch.THREE)); assertTrue(ShadowTracker.isCrewCopy(FlowResearch.THREE) || com.marketai.ai.AiTrader.isIdea(FlowResearch.THREE), "never counted as a normal trade");
    }

    @Test void aSignalIsAskedAgainOnlyWhileItIsValid() {
        var r = new FlowRetry<String>(); var t = at(12, 0, 0); assertTrue(r.hold("K", "signal", "STALE_BOOK", t, t.plusSeconds(20))); var h = r.take("K"); assertEquals("signal", h.signal()); assertFalse(h.expired(t.plusSeconds(60))); assertTrue(h.expired(t.plusSeconds(90))); assertNull(r.take("K"));
        assertFalse(r.hold("K", "signal", "STALE_BOOK", t, t.plusSeconds(90)), "asking again never makes it younger");
        assertTrue(r.waitForData("K", "WARMING_UP", t)); assertTrue(r.waitForData("K", "WARMING_UP", t.plusSeconds(20))); assertFalse(r.waitForData("K", "WARMING_UP", t.plusSeconds(40)), "then it goes on without the data"); assertFalse(r.waitForData("K", null, t)); assertFalse(r.waitForData("K", "LOW_FUTURES_VOLUME", t));
    }

    static final class Kept extends NoJournal {
        final ObjectMapper json = new ObjectMapper(); final Map<String, String> db = new HashMap<>(); int saves;
        @Override public void save(String id, Object v) { saves++; try { db.put(id, json.writeValueAsString(v)); } catch (Exception e) { throw new IllegalStateException(e); } }
        @Override public void delete(String id) { db.remove(id); }
        @Override public <T> Optional<T> load(String id, Class<T> type) { try { return db.containsKey(id) ? Optional.of(json.readValue(db.get(id), type)) : Optional.empty(); } catch (Exception e) { throw new IllegalStateException(e); } }
    }
    @Test void theReasonsSurviveARestart() {
        var j = new Kept(); var t = at(11, 0, 0); var s = new FlowStats(j); assertEquals(Map.of(), s.today(t));
        s.total("setups", t); s.refused(FlowStats.Stage.SIGNS, "4 of 5", "NIFTY", "only 3 of 5 signs agree", "3 agree", "4 agree", t); s.refused(FlowStats.Stage.ENTRY, "4 of 5", "NIFTY", "safety check: costs are 31.5% | too much", t); s.said("NIFTY: left out", t); s.save(); int n = j.saves; s.save(); assertEquals(n, j.saves, "nothing new, nothing written");
        var again = new FlowStats(j); again.total("setups", t); again.refused(FlowStats.Stage.SIGNS, "4 of 5", "NIFTY", "only 3 of 5 signs agree", t); again.refused(FlowStats.Stage.ENTRY, "4 of 5", "NIFTY", "safety check: costs are 28% | too much", t); var m = again.today(t);
        assertEquals(2, ((Number) m.get("setups")).intValue()); assertEquals("NIFTY: left out", m.get("last")); var rows = (List<?>) m.get("stages"); assertEquals(2, rows.size()); for (var r : rows) assertEquals(2, ((Number) ((Map<?, ?>) r).get("count")).intValue());
        assertTrue(rows.toString().contains("only 3 of 5 signs agree")); assertTrue(rows.toString().contains("costs are #% / too much")); assertEquals(4, ((List<?>) m.get("latest")).size()); assertEquals(Map.of(), again.today(t.plusSeconds(86400)), "every day starts at nothing");
        var broken = new FlowStats(new NoJournal() { @Override public void save(String id, Object v) { throw new IllegalStateException("database"); } @Override public <T> Optional<T> load(String id, Class<T> c) { throw new IllegalStateException("database"); } }); broken.total("setups", t); broken.save(); assertEquals(1, broken.today(t).get("setups"));
    }

    static ShadowTracker.Shadow pair(String strategy, double net, Map<String, Double> facts) {
        var s = new ShadowTracker.Shadow(); s.strategy = strategy; s.version = FlowResearch.VERSION; s.created = at(11, 0, 0); s.closed = s.created.plusSeconds(300); s.facts = new HashMap<>(facts); s.quantity = 100; s.entry = 100; s.premiumStop = 90; s.riskScale = 1; s.asTradedKnown = true; s.asTradedPnlInr = net; s.pnlKnown = true; s.paperLimit = true; s.riskStatus = "SHADOW_ONLY"; s.underlyingSymbol = "NIFTY"; return s;
    }
    @Test void bothRulesAreComparedOnTheSameKnownTrades() {
        var p = FlowResearch.PAIR; var closed = List.of(pair(p, 1000, Map.of("pairFlowOk", 1.0, "pairAccepted", 0.0, "pairThree", 1.0)), pair(p, -500, Map.of("pairFlowOk", 1.0, "pairAccepted", 0.0, "pairThree", 0.0)), pair(p, 500, Map.of("pairFlowOk", 1.0, "pairAccepted", 1.0, "pairThree", 1.0)), pair(p, 900, Map.of("pairFlowOk", 0.0, "pairAccepted", 0.0, "pairThree", 0.0, "pairNoDataStrict", 1.0)), pair(FlowResearch.THREE, 700, Map.of("strictToo", 1.0)), pair(FlowResearch.THREE, -300, Map.of("strictToo", 0.0)));
        var r = FlowResearch.report(closed); assertEquals(4, r.get("pairs")); assertEquals(1L, r.get("unknown")); assertEquals(75.0, (double) r.get("availablePct"), 1e-9); var c = (List<?>) r.get("compare"); var strict = (Map<?, ?>) c.get(1); var three = (Map<?, ?>) c.get(2);
        assertEquals(4, strict.get("setups"), "a setup it could not see still counts"); assertEquals(3, strict.get("known")); assertEquals(1, strict.get("noData")); assertEquals(2, strict.get("refused")); assertEquals(1, strict.get("taken")); assertEquals(.5, (double) strict.get("netR"), 1e-9);
        assertEquals(1.9, (double) strict.get("missedGainR"), 1e-9); assertEquals(1.0, (double) strict.get("knownMissedGainR"), 1e-9); assertEquals(.5, (double) strict.get("avoidedLossR"), 1e-9); assertEquals(1.9, (double) strict.get("everySetupR"), 1e-9); assertEquals(1.0, (double) strict.get("knownEverySetupR"), 1e-9);
        assertEquals(2, three.get("taken")); assertEquals(1.5, (double) three.get("netR"), 1e-9); assertEquals(0, ((Map<?, ?>) c.get(3)).get("setups"), "older pairs were never judged by the newer rules");
        var own = (List<?>) r.get("own"); assertEquals(FlowRule.values().length - 1, own.size()); assertEquals(2, ((Map<?, ?>) own.get(0)).get("taken")); assertEquals(1L, ((Map<?, ?>) own.get(0)).get("alsoStrict"));
    }
}
