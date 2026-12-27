package com.marketai.strategy;

import com.marketai.ai.AiTrader;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LossStreakTest {
    static Instant ist(int y, int mo, int d, int h, int mi) { return LocalDateTime.of(y, mo, d, h, mi).atZone(com.marketai.audit.Candles.IST).toInstant(); }

    static final Instant MON = ist(2026, 12, 21, 9, 0);

    static LossStreak.Line line(String id, double pnl, Instant closed) {
        return new LossStreak.Line(id, "NIFTY 26000 CE", "NIFTY", "CE", "Scalp call", 100, pnl < 0 ? 90 : 110, 90, 120, 75, pnl,
                closed.minusSeconds(900), closed, "reason", LossStreak.exitKind(100, pnl < 0 ? 90 : 110, 90, 120));
    }

    static LossStreak make(int trades, int offDays, Instant since) {
        return new LossStreak(new LossStreak.Saved(since, new ArrayList<>()), s -> { }, trades, offDays);
    }

    @Test void resumesAtOpenOfTheDayAfterTheOffDay() {
        assertEquals(ist(2026, 12, 23, 9, 15), LossStreak.resumeAt(ist(2026, 12, 21, 11, 0), 1), "Monday loss: Tuesday off, back Wednesday");
        assertEquals(ist(2026, 12, 28, 9, 15), LossStreak.resumeAt(ist(2026, 12, 24, 14, 0), 1), "Thursday loss: Friday off, back Monday");
        assertEquals(ist(2026, 12, 29, 9, 15), LossStreak.resumeAt(ist(2026, 12, 25, 10, 0), 1), "Friday loss: Monday off, back Tuesday");
        assertEquals(ist(2026, 12, 22, 9, 15), LossStreak.resumeAt(ist(2026, 12, 21, 11, 0), 0), "no extra off day: back next morning");
        assertEquals(ist(2026, 12, 24, 9, 15), LossStreak.resumeAt(ist(2026, 12, 21, 11, 0), 2));
    }

    @Test void threeLossesInARowStartAPause() {
        var s = make(3, 1, MON);
        var closed = List.of(line("a", -100, MON.plusSeconds(3600)), line("b", -50, MON.plusSeconds(7200)), line("c", -80, MON.plusSeconds(10800)));
        Instant now = MON.plusSeconds(10900);
        assertNull(s.pauseReason(now));
        var ep = s.evaluate(closed, now);
        assertNotNull(ep);
        assertEquals(3, ep.trades().size());
        assertEquals(-230, ep.totalPnl(), 1e-9);
        assertEquals(ist(2026, 12, 23, 9, 15), ep.resumeAt());
        assertTrue(s.pauseReason(now).contains("3 losing trades in a row"));
        assertTrue(s.pauseReason(now).contains("Wed 23 Dec at 09:15"), s.pauseReason(now));
        assertNull(s.pauseReason(ist(2026, 12, 23, 9, 16)), "the pause ends by itself");
    }

    @Test void aWinOrABreakEvenBreaksTheStreak() {
        var s = make(3, 1, MON);
        Instant now = MON.plusSeconds(20000);
        assertNull(s.evaluate(List.of(line("a", -1, MON.plusSeconds(100)), line("b", 5, MON.plusSeconds(200)), line("c", -1, MON.plusSeconds(300))), now));
        assertNull(s.evaluate(List.of(line("a", -1, MON.plusSeconds(100)), line("b", -1, MON.plusSeconds(200)), line("c", 0, MON.plusSeconds(300))), now), "break-even is not a loss");
        assertNull(s.evaluate(List.of(line("a", -1, MON.plusSeconds(100)), line("b", -1, MON.plusSeconds(200))), now), "only two trades");
        assertNotNull(s.evaluate(List.of(line("w", 9, MON.plusSeconds(50)), line("a", -1, MON.plusSeconds(100)), line("b", -1, MON.plusSeconds(200)), line("c", -1, MON.plusSeconds(300))), now), "an older win does not matter");
    }

    @Test void tradesBeforeTheFeatureStartedDoNotCount() {
        var s = make(3, 1, MON.plusSeconds(1000));
        var old = List.of(line("a", -1, MON.plusSeconds(100)), line("b", -1, MON.plusSeconds(200)), line("c", -1, MON.plusSeconds(300)));
        assertNull(s.evaluate(old, MON.plusSeconds(5000)));
    }

    @Test void afterAPauseOnlyNewTradesCountTowardTheNextOne() {
        var s = make(3, 1, MON);
        var first = new ArrayList<>(List.of(line("a", -1, MON.plusSeconds(100)), line("b", -1, MON.plusSeconds(200)), line("c", -1, MON.plusSeconds(300))));
        var ep = s.evaluate(first, MON.plusSeconds(400));
        assertNotNull(ep);
        // a trade that closes during the pause (a position that was still open) does not count
        first.add(line("d", -1, MON.plusSeconds(500)));
        assertNull(s.evaluate(first, ep.resumeAt().plusSeconds(60)), "old losses never trigger twice");
        var later = ep.resumeAt().plusSeconds(3600);
        first.add(line("e", -1, later)); first.add(line("f", -1, later.plusSeconds(60)));
        assertNull(s.evaluate(first, later.plusSeconds(120)), "two new losses are not enough");
        first.add(line("g", -1, later.plusSeconds(120)));
        assertNotNull(s.evaluate(first, later.plusSeconds(180)));
        assertEquals(2, s.status(first, later.plusSeconds(180)).get("pauses"));
    }

    @Test void noNewPauseWhileOneIsRunning() {
        var s = make(3, 1, MON);
        var closed = List.of(line("a", -1, MON.plusSeconds(100)), line("b", -1, MON.plusSeconds(200)), line("c", -1, MON.plusSeconds(300)));
        assertNotNull(s.evaluate(closed, MON.plusSeconds(400)));
        assertNull(s.evaluate(closed, MON.plusSeconds(500)));
    }

    @Test void zeroTradesTurnsItOff() {
        var s = make(0, 1, MON);
        assertFalse(s.enabled());
        assertNull(s.evaluate(List.of(line("a", -1, MON.plusSeconds(100)), line("b", -1, MON.plusSeconds(200)), line("c", -1, MON.plusSeconds(300))), MON.plusSeconds(400)));
    }

    @Test void statusCountsTheCurrentLosingRun() {
        var s = make(3, 1, MON);
        var closed = List.of(line("w", 5, MON.plusSeconds(100)), line("a", -1, MON.plusSeconds(200)), line("b", -1, MON.plusSeconds(300)));
        var st = s.status(closed, MON.plusSeconds(400));
        assertEquals(2, st.get("run"));
        assertEquals(false, st.get("paused"));
    }

    @Test void analysisIsStoredOnceAndRetriesAreLimited() {
        var s = make(3, 1, MON);
        var closed = List.of(line("a", -1, MON.plusSeconds(100)), line("b", -1, MON.plusSeconds(200)), line("c", -1, MON.plusSeconds(300)));
        var ep = s.evaluate(closed, MON.plusSeconds(400));
        assertNotNull(s.needsAnalysis());
        for (int i = 0; i < LossStreak.MAX_ATTEMPTS; i++) s.recordFailure(ep.triggeredAt(), "no answer");
        assertNull(s.needsAnalysis(), "gives up after six tries");
        var s2 = make(3, 1, MON);
        var ep2 = s2.evaluate(closed, MON.plusSeconds(400));
        s2.recordAnalysis(ep2.triggeredAt(), new AiTrader.Postmortem("why", List.of(), List.of("x")), MON.plusSeconds(500));
        assertNull(s2.needsAnalysis());
        assertEquals("why", ((LossStreak.Episode) s2.status(closed, MON.plusSeconds(600)).get("episode")).analysis().summary());
    }

    @Test void factsDescribeWhatTheTradesShare() {
        var f = LossStreak.facts(List.of(line("a", -1, MON.plusSeconds(1000)), line("b", -1, MON.plusSeconds(2000)), line("c", -1, MON.plusSeconds(3000))));
        assertTrue(f.get(0).contains("All 3 trades were on NIFTY"));
        assertTrue(f.get(1).contains("up signal"));
        assertTrue(f.get(2).startsWith("3 closed at the stop"));
        assertTrue(f.get(3).contains("15 min"));
    }

    @Test void exitKindComparesWithThePlan() {
        assertEquals("stop", LossStreak.exitKind(100, 90.5, 90, 120));
        assertEquals("target", LossStreak.exitKind(100, 119, 90, 120));
        assertEquals("time or manual exit", LossStreak.exitKind(100, 97, 90, 120));
    }

    static LossStreak.Episode paused(LossStreak s, List<LossStreak.Line> closed) { return s.evaluate(closed, MON.plusSeconds(400)); }

    static List<LossStreak.Line> three() { return List.of(line("a", -1, MON.plusSeconds(100)), line("b", -1, MON.plusSeconds(200)), line("c", -1, MON.plusSeconds(300))); }

    static AiTrader.Study study(String plan) { return new AiTrader.Study("choppy", List.of(), List.of(), List.of(), plan, ""); }

    @Test void studyWaitsForThePostMortemThenRunsOnce() {
        var s = make(3, 1, MON);
        var ep = paused(s, three());
        Instant now = MON.plusSeconds(500);
        assertNull(s.studyDue(now), "post-mortem not written yet");
        s.recordAnalysis(ep.triggeredAt(), new AiTrader.Postmortem("why", List.of(), List.of()), now);
        assertNotNull(s.studyDue(now));
        s.recordStudy(ep.triggeredAt(), study("plan 1"), now);
        assertNull(s.studyDue(now.plusSeconds(3600)), "written already, not yet near the resume time");
    }

    @Test void studyStartsAfterThePostMortemRunsOutOfTries() {
        var s = make(3, 1, MON);
        var ep = paused(s, three());
        for (int i = 0; i < LossStreak.MAX_ATTEMPTS; i++) s.recordFailure(ep.triggeredAt(), "no answer");
        assertNotNull(s.studyDue(MON.plusSeconds(500)));
    }

    @Test void studyIsRefreshedOnceBeforeTradingResumes() {
        var s = make(3, 1, MON);
        var ep = paused(s, three());
        s.recordAnalysis(ep.triggeredAt(), new AiTrader.Postmortem("why", List.of(), List.of()), MON.plusSeconds(500));
        s.recordStudy(ep.triggeredAt(), study("plan 1"), MON.plusSeconds(600));
        Instant window = ep.resumeAt().minusSeconds(30 * 60);
        assertNotNull(s.studyDue(window), "inside the last 45 minutes");
        s.recordStudy(ep.triggeredAt(), study("plan 2"), window);
        assertNull(s.studyDue(window.plusSeconds(60)), "refreshed once, that is enough");
        assertEquals("plan 2", s.activeStudy(window).nextSession());
        assertNull(s.studyDue(ep.resumeAt().plusSeconds(60)), "never after trading resumed");
    }

    @Test void studyFailuresAreLimited() {
        var s = make(3, 1, MON);
        var ep = paused(s, three());
        s.recordAnalysis(ep.triggeredAt(), new AiTrader.Postmortem("why", List.of(), List.of()), MON.plusSeconds(500));
        for (int i = 0; i < LossStreak.MAX_STUDY_TRIES; i++) s.recordStudyFailure(ep.triggeredAt(), "no answer");
        assertNull(s.studyDue(MON.plusSeconds(600)));
    }

    @Test void judgeSeesTheStudyForFiveDaysAfterResuming() {
        var s = make(3, 1, MON);
        var ep = paused(s, three());
        assertNull(s.activeStudy(MON.plusSeconds(500)));
        s.recordStudy(ep.triggeredAt(), study("plan"), MON.plusSeconds(500));
        assertNotNull(s.activeStudy(ep.resumeAt().plusSeconds(3600)));
        assertNull(s.activeStudy(ep.resumeAt().plusSeconds(6L * 86400)));
    }
}
