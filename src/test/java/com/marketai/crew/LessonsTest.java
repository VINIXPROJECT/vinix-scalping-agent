package com.marketai.crew;

import com.marketai.strategy.ShadowTracker;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class LessonsTest {
    static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");

    static ShadowTracker.Shadow trade(String sym, String dir, String istTimeUtc, double r, int daysAgo) {
        var s = new ShadowTracker.Shadow();
        s.id = UUID.randomUUID();
        s.underlyingSymbol = sym; s.direction = dir; s.r = r; s.status = "CLOSED"; s.outcome = r > 0 ? "Target" : "Stop";
        s.created = Instant.parse("2026-12-" + String.format("%02d", 22 - daysAgo) + "T" + istTimeUtc + "Z");
        s.closed = s.created.plusSeconds(600);
        s.entry = 100; s.premiumStop = 80; s.quantity = 75; s.pnlKnown = true; s.pnlInr = r * 1500; s.asTradedKnown = true; s.asTradedPnlInr = s.pnlInr; s.asTradedExit = 100; // a checked option result of the same size
        return s;
    }

    @Test void theSessionHasFiveParts() {
        assertEquals("09:15-09:45", Lessons.window(Instant.parse("2026-12-22T04:14:00Z"))); assertEquals("09:45-11:00", Lessons.window(Instant.parse("2026-12-22T04:15:00Z"))); assertEquals("11:00-13:00", Lessons.window(Instant.parse("2026-12-22T05:30:00Z")));
        assertEquals("13:00-14:30", Lessons.window(Instant.parse("2026-12-22T07:30:00Z"))); assertEquals("14:30-15:30", Lessons.window(Instant.parse("2026-12-22T09:00:00Z")));
    }
    static final LessonRules.Limits L = LessonRules.Limits.DEFAULT;
    static Lessons book() { return new Lessons(null, null, null, null); }
    static List<ShadowTracker.Shadow> many(int n, int days, double r) { var l = new ArrayList<ShadowTracker.Shadow>(); for (int i = 0; i < n; i++) l.add(trade("NIFTY", "CE", "04:20:00", r, 1 + i % days)); return l; }
    static final Instant AT = Instant.parse("2026-12-22T04:20:00Z"); // 09:50 IST, the window of these trades

    @Test void aBlockNeedsTradesDaysAndLosingRecentTrades() {
        var b = book(); b.study(many(7, 7, -.5), AT); assertTrue(b.allFilters().isEmpty()); b.study(many(8, 8, -.5), AT); assertEquals("WARN", b.allFilters().get(0).level(), "eight trades were a block before"); assertNull(b.avoid("NIFTY", "CE", AT)); b.study(many(15, 8, -.5), AT); assertEquals("PENALTY", b.allFilters().get(0).level());
        b.study(many(29, 12, -.5), AT); assertNull(b.avoid("NIFTY", "CE", AT)); b.study(many(30, 9, -.5), AT); assertNull(b.avoid("NIFTY", "CE", AT), "too few days"); b.study(many(30, 12, -.2), AT); assertTrue(b.allFilters().isEmpty(), "not bad enough");
        var better = many(40, 12, -.8); for (int i = 0; i < 10; i++) { var s = trade("NIFTY", "CE", "04:20:00", .5, 0); s.created = AT.minusSeconds(200 - i); s.closed = AT.minusSeconds(100 - i); better.add(s); } b.study(better, AT); assertNull(b.avoid("NIFTY", "CE", AT), "the latest trades win again"); assertEquals("PENALTY", b.allFilters().get(0).level());
        b.study(many(30, 12, -.5), AT); assertNotNull(b.avoid("NIFTY", "CE", AT)); assertNull(b.avoid("NIFTY", "PE", AT)); assertNull(b.avoid("SENSEX", "CE", AT)); assertNull(b.avoid("NIFTY", "CE", AT.plusSeconds(7200)), "another part of the day"); var f = b.allFilters().get(0); assertEquals(30, f.trades()); assertEquals(12, f.days()); assertNotNull(f.until()); assertTrue(f.reason().contains("30 verified trades on 12 days"));
    }
    @Test void aBlockEndsAndIsJudgedAgain() {
        var old = many(30, 12, -.5); var b = book(); b.study(old, AT); var day = 86400L; assertNotNull(b.avoid("NIFTY", "CE", AT.plusSeconds(4 * day))); var end = AT.plusSeconds(5 * day); assertNull(b.avoid("NIFTY", "CE", end), "ends by itself, even when nobody studies");
        b.study(old, end); assertEquals("PENALTY", b.allFilters().get(0).level()); assertTrue(b.allFilters().get(0).recovering()); assertNull(b.avoid("NIFTY", "CE", end), "without new results it is let in again, on trial");
        var c = book(); c.study(old, AT); var more = new ArrayList<>(old); for (int i = 0; i < 5; i++) more.add(later(-.6, 1 + i % 3)); c.study(more, AT.plusSeconds(4 * day)); assertEquals(5, c.allFilters().get(0).seen(), "what it kept out is followed"); c.study(more, end); assertNotNull(c.avoid("NIFTY", "CE", end), "it would have lost too: another round"); assertEquals(2, c.allFilters().get(0).times());
        var d = book(); d.study(old, AT); var won = new ArrayList<>(old); for (int i = 0; i < 5; i++) won.add(later(.8, 1)); d.study(won, AT.plusSeconds(2 * day)); assertNull(d.avoid("NIFTY", "CE", AT.plusSeconds(2 * day)), "lifted early");
        d.study(won, AT.plusSeconds(8 * day)); assertFalse(d.allFilters().stream().anyMatch(Lessons.Filter::recovering), "and the trial ends too");
    }
    static ShadowTracker.Shadow later(double r, int days) { var s = trade("NIFTY", "CE", "04:20:00", r, 0); s.created = AT.plusSeconds(days * 86400L); s.closed = s.created.plusSeconds(600); return s; }

    @Test void theFinestGroupWithEnoughTradesDecides() {
        var l = new ArrayList<ShadowTracker.Shadow>(); for (int i = 0; i < 60; i++) { var s = trade("NIFTY", "CE", "04:20:00", i < 30 ? -1 : .4, 1 + i % 12); s.strategy = com.marketai.ai.AiTrader.SCALP; s.version = "v"; s.family = i < 30 ? "BREAKOUT" : "PULLBACK"; s.regime = "TREND_UP"; l.add(s); }
        var b = book(); b.study(l, AT); assertEquals(LessonRules.Level.BLOCK, b.scalper("v", "NIFTY", "CE", "BREAKOUT", "TREND_UP", AT).level()); assertEquals(LessonRules.Level.NONE, b.scalper("v", "NIFTY", "CE", "PULLBACK", "TREND_UP", AT).level(), "its own record is good"); assertEquals(LessonRules.Level.BLOCK, b.scalper("v", "NIFTY", "CE", "RETEST", "TREND_UP", AT).level(), "no record of its own: the wider group counts");
        assertEquals(LessonRules.Level.NONE, b.scalper("w", "NIFTY", "CE", "BREAKOUT", "TREND_UP", AT).level(), "another version"); assertNull(b.avoid("NIFTY", "CE", AT), "the fixed rules have their own groups");
    }
    @Test void onlyVerifiedTradesCount() {
        for (int what = 0; what < 4; what++) { var l = many(30, 12, -.5); for (var s : l) switch (what) { case 0 -> s.pnlKnown = false; case 1 -> s.exitStale = true; case 2 -> s.unseenSeconds = 300; default -> s.borrowedPremium = true; } var b = book(); b.study(l, AT); assertTrue(b.allFilters().isEmpty(), "case " + what); }
        var b = book(); b.study(many(30, 12, -.5), AT.plusSeconds(75L * 86400)); assertTrue(b.allFilters().isEmpty(), "older than 60 days");
    }
    @Test void blocksSurviveARestartAndResultsAreCompared() {
        var saved = new java.util.HashMap<String, Object>(); var j = new com.marketai.phase4.NoJournal() { @Override public void save(String id, Object v) { saved.put(id, v); } @Override public <T> java.util.Optional<T> load(String id, Class<T> t) { return java.util.Optional.ofNullable(t.cast(saved.get(id))); } };
        var a = new Lessons(j, null, null, null); var l = many(30, 12, -.5); for (int i = 0; i < 30; i++) l.get(i).lesson = i < 10 ? 3 : i < 20 ? 2 : 0; a.study(l, AT); var again = new Lessons(j, null, null, null); again.study(l, AT.plusSeconds(60)); assertEquals(a.allFilters().get(0).until(), again.allFilters().get(0).until(), "the end does not move with a restart");
        var c = a.compared(); assertEquals(30, c.get(0).get("trades")); assertEquals(20, c.get(1).get("trades")); assertEquals(10, c.get(2).get("trades")); assertEquals(-5.0, (double) c.get(1).get("leftOutR"), 1e-9);
    }

    @Test void theBoardKeepsOnlyTheNewestTracesAndKnownAgents() {
        var b = new CrewBoard();
        for (int i = 0; i < 40; i++) b.add(new CrewBoard.Trace("t" + i, Instant.now(), "NIFTY", "c", "Suggested", List.of()));
        assertEquals(CrewBoard.MAX_TRACES, b.traces().size());
        assertEquals("t39", b.traces().get(0).id(), "newest first");
        b.beat("Scout", "ok");
        b.beat("Nobody", "ignored");
        assertNotNull(b.beatOf("Scout"));
        assertNull(b.beatOf("Nobody"));
        assertEquals(7, CrewBoard.AGENTS.size());
    }

    @Test void moneyCountsNotTheIndexMove() {
        var l = many(30, 12, 1); for (var s : l) { s.pnlInr = s.asTradedPnlInr = -900; } var b = book(); b.study(l, AT); assertNotNull(b.avoid("NIFTY", "CE", AT)); // right about the index, lost on the option
    }
}
