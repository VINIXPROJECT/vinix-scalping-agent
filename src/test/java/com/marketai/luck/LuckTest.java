package com.marketai.luck;

import com.marketai.controller.NseOptionsController;
import com.marketai.domain.MarketTick;
import com.marketai.market.Ladder;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

import static com.marketai.luck.LuckEngine.Phase.*;
import static org.junit.jupiter.api.Assertions.*;

class LuckTest {
    static final String IX = "NSE_INDEX|Nifty 50", FUT = "NSE_FO|F", CE = "NSE_FO|C25000", PE = "NSE_FO|P25000";
    static MarketTick tick(String key, double px, double bid, double ask, long bq, long aq, long vol, long oi, double delta, Instant t) { return new MarketTick(key, BigDecimal.valueOf(px), BigDecimal.valueOf(bid), BigDecimal.valueOf(ask), bq, aq, vol, oi, BigDecimal.valueOf(delta), BigDecimal.ZERO, t, t); }
    static Ladder ladder(double bid, double ask, long bq, long aq, double step, Instant t) { var b = new ArrayList<Ladder.Level>(); var a = new ArrayList<Ladder.Level>(); for (int i = 0; i < 5; i++) { b.add(new Ladder.Level(Math.round((bid - i * step) * 100) / 100.0, bq)); a.add(new Ladder.Level(Math.round((ask + i * step) * 100) / 100.0, aq)); } return new Ladder(b, a, t); }

    /** A little market: four updates a second of index, future, call and put. mood 0 = quiet, up or down = everything pushes that way. */
    static final class Market {
        final LuckConfig k = new LuckConfig(); final List<String> told = new ArrayList<>(); LuckEngine e; Instant t = Instant.parse("2026-12-30T04:30:00Z"); double average, spot = 25_000, call = 120, put = 120, gap = 0.1; long vol = 1_000_000, optVol = 500_000, callOi = 5_000_000, putOi = 5_000_000, lot = 65, offered = 5000; int n; boolean options = true, future = true;
        Market() { this(c -> { }); }
        Market(java.util.function.Consumer<LuckConfig> set) { set.accept(k); e = new LuckEngine(k, (a, b) -> told.add(a + ": " + b)); e.plans(List.of(plan())); }
        LuckEngine.Plan plan() { return new LuckEngine.Plan(IX, "NIFTY", FUT, List.of(new LuckEngine.Contract(CE, true, 25_000, (int) lot, 0.05, "2027-01-05"), new LuckEngine.Contract(PE, false, 25_000, (int) lot, 0.05, "2027-01-05"))); }
        LuckEngine.Machine m() { return e.machines().iterator().next(); }
        static double r(double v) { return Math.round(v * 20) / 20.0; }
        /** drift = points of the index in this quarter of a second; push = which side is in a hurry (-1, 0, 1). */
        void step(double drift, int push) {
            t = t.plusMillis(250); n++; double wave = push == 0 ? 4 * Math.sin(n / 38.0) - 4 * Math.sin((n - 1) / 38.0) : 0; spot += drift + wave; double d = drift + wave; call = Math.max(1, call + 0.5 * d); put = Math.max(1, put - 0.5 * d);
            e.on(tick(IX, r(spot), 0, 0, 0, 0, 0, 0, 0, t), null, 0, t); optVol += 650;
            if (options) { quote(CE, call, callOi, 0.5); quote(PE, put, putOi, -0.5); }
            if (future) { double f = r(spot + 60), bid = f - 0.5, ask = f + 0.5; int side = push != 0 ? push : n % 7 == 0 ? 0 : n % 2 == 0 ? 1 : -1; long size = push != 0 ? 1300 : 65 * (1 + n % 3); vol += side == 0 ? 0 : size; long bq = push > 0 ? 3000 : push < 0 ? 600 : 1500, aq = push > 0 ? 600 : push < 0 ? 3000 : 1500; e.on(tick(FUT, side >= 0 ? ask : bid, bid, ask, bq, aq, vol, 0, 0, t), ladder(bid, ask, bq, aq, 0.5, t), f, t); }
            e.clock(t);
        }
        void quote(String key, double mid, long oi, double delta) { double bid = r(mid - gap / 2), ask = r(bid + gap); e.on(tick(key, bid, bid, ask, offered, offered, optVol, oi, delta, t), ladder(bid, ask, offered, offered, 0.05, t), average > 0 ? average : mid - 1, t); }
        Market quiet(int seconds) { for (int i = 0; i < seconds * 4; i++) step(0, 0); return this; }
        Market push(int side, int quarters, double points) { for (int i = 0; i < quarters; i++) step(side * points, side); return this; }
        Market warm() { return quiet(320); }
        LuckTrade last() { return e.trades.get(e.trades.size() - 1); }
    }

    /* ---------- what is read from the future ---------- */
    @Test void ordersAddedAndTakenAwayAreCountedTheRightWay() {
        var f = new LuckFlow(); var t = Instant.parse("2026-12-30T04:30:00Z"); f.on(tick(FUT, 100, 100, 101, 50, 50, 10, 0, 0, t), null, t);
        f.on(tick(FUT, 100, 100, 101, 80, 50, 10, 0, 0, t.plusMillis(200)), null, t.plusMillis(200)); // 30 more buyers at the same price: +30
        f.on(tick(FUT, 100, 100, 101, 80, 20, 10, 0, 0, t.plusMillis(400)), null, t.plusMillis(400)); // 30 sellers gone: +30
        f.on(tick(FUT, 100, 101, 102, 40, 60, 10, 0, 0, t.plusMillis(600)), null, t.plusMillis(600)); // bid and ask one step higher: +40 buyers there, the 20 old sellers are bought
        var r = f.read(t.plusMillis(700), 0); double depth = (50 + 65 + 50 + 50) / 4.0; assertEquals((30 + 30 + 40 + 20) / depth, r.ofi(), 1e-9); assertEquals((101 * 60 + 102 * 40) / 100.0, r.micro(), 1e-9, "the side with fewer waiting orders pulls the price");
        assertTrue(LuckFlow.obi(ladder(100, 101, 300, 100, 1, t), 0, 0) > 0.49); assertEquals(-0.5, LuckFlow.obi(null, 25, 75), 1e-9);
    }
    @Test void aBurstOfBuyersStandsOutAgainstTheLastFiveMinutes() {
        var m = new Market().warm(); var quiet = m.m().read; assertNull(quiet.problem(), quiet.problem()); assertTrue(Math.abs(quiet.cvdZ()) < 3 && Math.abs(quiet.obi()) < 0.01, quiet.toString()); assertTrue(quiet.range() > 1 && quiet.range() < 12, quiet.toString());
        m.push(1, 40, 0.2); var r = m.m().read; assertTrue(r.cvdZ() > 1.5 && r.obi() > 0.25 && r.ofi() > 0 && r.slope() > 0 && r.tilt() > 0, r.toString());
    }
    @Test void nothingIsJudgedBeforeItIsWarm() { var m = new Market().quiet(60); assertEquals(BLOCKED, m.m().phase); assertTrue(m.m().why.contains("Learning what is normal"), m.m().why); m.push(1, 20, 0.6); assertTrue(m.e.trades.isEmpty() && m.e.signals.isEmpty()); }

    /* ---------- a whole trade ---------- */
    static Market bought(java.util.function.Consumer<LuckConfig> set, int side) { var m = new Market(set).warm(); assertEquals(FLAT, m.m().phase, m.m().why); for (int i = 0; i < 60 && m.m().phase != IN_POSITION; i++) m.step(side * 0.2, side); assertEquals(IN_POSITION, m.m().phase, m.m().why + " " + m.m().checks); return m; }
    @Test void buysACallAndTakesTheTarget() {
        var m = bought(c -> { }, 1); var t = m.last(); assertTrue(t.call); assertEquals("NIFTY 25000 call", t.name); assertEquals(65, t.quantity); assertTrue(t.stop < t.entry && t.target > t.entry); assertEquals(2 * t.risk, t.target - t.entry, 0.06); assertTrue(Duration.between(t.signalAt, t.openedAt).toMillis() >= 250, "never at the price that caused the signal"); assertTrue(t.checks.stream().allMatch(LuckEngine.Check::passed) && t.checks.size() == 9, t.checks.toString());
        for (int i = 0; i < 200 && t.open(); i++) m.step(0.6, 1); assertEquals("CLOSED", t.status); assertEquals("Target", t.exitReason); assertTrue(t.counted()); assertEquals((t.exit - t.entry) * 65, t.grossInr, 1e-6); assertEquals(t.grossInr - com.marketai.audit.CostModel.forKey(CE).roundTrip(t.entry, t.exit, 65), t.netInr, 1e-6); assertTrue(t.netInr > 0); assertEquals(t.netInr, m.e.dayNet, 1e-9); assertNotNull(t.after1); assertNotNull(t.after5);
    }
    @Test void buysAPutWhenEverythingFalls() { var m = bought(c -> { }, -1); var t = m.last(); assertFalse(t.call); assertEquals("NIFTY 25000 put", t.name); assertTrue(t.stop < t.entry, "a bought put also has its stop below the entry price"); for (int i = 0; i < 200 && t.open(); i++) m.step(-0.6, -1); assertEquals("Target", t.exitReason); assertTrue(t.netInr > 0); }
    @Test void theStopIsTakenAtOnce() { var m = bought(c -> c.exitObi = 9, 1); var t = m.last(); for (int i = 0; i < 100 && t.open(); i++) m.step(-0.8, 0); assertEquals("Stop", t.exitReason); assertTrue(t.netInr < 0 && t.exit <= t.stop); assertTrue(m.m().why.contains("Pause after a loss") || m.m().phase == BLOCKED, m.m().why); }
    @Test void leavesWhenTheOrderFlowTurns() { var m = bought(c -> { }, 1); var t = m.last(); for (int i = 0; i < 40 && t.open(); i++) m.step(0, -1); assertEquals("Order flow turned", t.exitReason); assertEquals("CLOSED", t.status); }
    @Test void leavesWhatDoesNotMoveAndWhatTakesTooLong() {
        var m = bought(c -> { }, 1); var t = m.last(); m.push(1, 2, -0.6); for (int i = 0; i < 400 && t.open(); i++) m.step(0, 1); assertEquals("Did not move in time", t.exitReason); assertTrue(Duration.between(t.openedAt, t.closedAt).toSeconds() <= 47);
        var x = bought(c -> c.targetR = 50, 1); var u = x.last(); x.push(1, 4, 0.6); for (int i = 0; i < 700 && u.open(); i++) x.step(0, 1); assertEquals("Time limit", u.exitReason); assertTrue(Duration.between(u.openedAt, u.closedAt).toSeconds() <= 122);
    }
    @Test void aProfitIsLockedAndNeverGivenBackCompletely() { var m = bought(c -> { c.targetR = 50; c.exitObi = 9; }, 1); var t = m.last(); double first = t.stop; for (int i = 0; i < 40; i++) m.step(0.6, 1); assertTrue(t.open() && t.stop > t.entry && t.stop > first, "stop " + t.stop + " entry " + t.entry); for (int i = 0; i < 100 && t.open(); i++) m.step(-0.8, 0); assertEquals("Locked profit", t.exitReason); assertTrue(t.exit > t.entry); }

    /* ---------- what is left out ---------- */
    static String left(java.util.function.Consumer<LuckConfig> set, java.util.function.Consumer<Market> change) { var m = new Market(set).warm(); change.accept(m); m.push(1, 16, 0.6); assertTrue(m.e.trades.isEmpty(), m.m().why); assertFalse(m.e.signals.isEmpty(), m.m().why); var s = m.e.signals.get(0); assertEquals("LEFT", s.result); m.quiet(65); assertNotNull(s.after1); assertNotNull(s.after60); assertNotNull(s.net60, "also followed when it is not traded"); assertNotNull(s.index5); return s.reason; }
    @Test void everyCheckCanSayNo() {
        assertEquals("Pays for its costs", left(c -> c.moveFactor = 0.05, m -> { })); assertEquals("Gap of the option", left(c -> { }, m -> m.gap = 2)); assertEquals("Open positions", left(c -> { }, m -> m.callOi += 400_000)); assertEquals("Money for one lot", left(c -> c.capital = 1000, m -> { })); assertEquals("Enough on offer", left(c -> { }, m -> m.offered = 10)); assertEquals("Gap of the future", left(c -> c.maxFutureSpread = 0.001, m -> { })); assertEquals("Pace of trading", left(c -> c.maxPace = 0.5, m -> { }));
        assertEquals("Straddle", left(c -> { }, m -> m.average = 200));
    }
    @Test void anOldOptionPriceIsNeverBought() { var m = new Market().warm(); m.options = false; m.push(1, 60, 0.2); assertTrue(m.e.trades.isEmpty()); assertTrue(m.e.signals.stream().allMatch(s -> !"TAKEN".equals(s.result))); }
    @Test void anOrderThatPriceRunsAwayFromIsGivenUp() {
        var m = new Market().warm(); for (int i = 0; i < 60 && m.m().phase != PENDING_ENTRY; i++) m.step(0.6, 1); assertEquals(PENDING_ENTRY, m.m().phase); double limit = m.m().order.limit; m.call += 6; for (int i = 0; i < 14; i++) m.step(0, 1); assertTrue(m.e.trades.isEmpty(), "never above " + limit); assertTrue(m.e.signals.stream().anyMatch(s -> "NOT_FILLED".equals(s.result))); }
    @Test void partOfTheOrderBookIsNotEnough() { var q = new LuckEngine.Quote(); q.ladder = new Ladder(List.of(new Ladder.Level(100, 40), new Ladder.Level(99.5, 40)), List.of(new Ladder.Level(101, 40), new Ladder.Level(101.5, 40)), Instant.EPOCH); assertEquals((40 * 101 + 25 * 101.5) / 65, LuckEngine.fill(q, true, 65, 102), 1e-9); assertTrue(Double.isNaN(LuckEngine.fill(q, true, 65, 101.2))); assertTrue(Double.isNaN(LuckEngine.fill(q, true, 100, 200))); assertEquals((40 * 100 + 25 * 99.5) / 65, LuckEngine.fill(q, false, 65, 0), 1e-9); }

    /* ---------- safety ---------- */
    @Test void aBrokenLineStartsEverythingAgain() {
        var m = new Market().warm(); m.e.lineDown(); m.e.clock(m.t.plusMillis(100)); assertEquals(BLOCKED, m.m().phase); m.step(0, 0); assertEquals(1, m.e.resets); assertTrue(m.m().why.contains("Learning"), m.m().why); m.quiet(130); assertEquals(FLAT, m.m().phase);
        m.future = false; m.quiet(20); assertEquals("No fresh price of the future", m.m().why); m.future = true; m.quiet(2); assertEquals(2, m.e.resets, "a long silence is a break too");
    }
    @Test void theDailyLossLimitEndsTheDayAndCannotBeSwitchedAway() {
        var m = bought(c -> { c.exitObi = 9; c.dailyLoss = 50; }, 1); var t = m.last(); for (int i = 0; i < 100 && t.open(); i++) m.step(-0.8, 0); assertTrue(m.e.killed); assertEquals(1, m.told.size()); m.e.switchOn(); assertTrue(m.e.killed); m.warm(); m.push(1, 60, 0.2); assertEquals(1, m.e.trades.size()); assertTrue(m.m().why.contains("daily loss limit"), m.m().why);
        m.t = m.t.plusSeconds(86_400); m.quiet(1); assertFalse(m.e.killed, "a new day"); assertEquals(0.0, m.e.dayNet, 1e-9);
    }
    @Test void yourOwnStop() { var m = bought(c -> { }, 1); var t = m.last(); m.e.switchOff(false, m.t); m.step(0, 0); assertTrue(t.open(), "an open trade goes on"); m.e.switchOff(true, m.t); for (int i = 0; i < 8; i++) m.step(0, 0); assertEquals("You closed it", t.exitReason); m.quiet(70); m.push(1, 60, 0.2); assertEquals(1, m.e.trades.size()); assertEquals("You stopped new trades", m.m().why); m.e.switchOn(); m.warm(); m.push(1, 60, 0.2); assertTrue(m.e.trades.size() > 1); }
    @Test void noPriceForTheExitStopsNewTradesAndIsNotCounted() { var m = bought(c -> { }, 1); var t = m.last(); m.options = false; m.quiet(35); assertTrue(m.e.killed); assertTrue(m.told.get(0).contains("No price of"), m.told.toString()); m.t = Instant.parse("2026-12-30T10:00:30Z"); m.e.clock(m.t); m.e.clock(m.t.plusSeconds(1)); assertFalse(t.open()); assertEquals("UNSURE", t.quality); assertFalse(t.counted()); }
    @Test void sevenOrdersASecondWithRoomForExits() { var e = new LuckEngine(new LuckConfig(), (a, b) -> { }); var t = Instant.parse("2026-12-30T04:30:00Z"); int in = 0, out = 0; for (int i = 0; i < 20; i++) if (e.order(1, true, t)) in++; for (int i = 0; i < 20; i++) if (e.order(1, false, t)) out++; assertEquals(4, in); assertEquals(3, out); assertTrue(e.order(1, false, t.plusMillis(500))); assertFalse(e.order(1, true, t.plusMillis(500))); }
    @Test void aRestartSellsWhatWasOpenFirst() {
        var m = bought(c -> { }, 1); var old = m.last(); var n = new Market(); n.t = m.t.plusSeconds(60); n.e.restore(new ArrayList<>(List.of(old)), List.of(), n.t); n.quiet(3); assertEquals("CLOSED", old.status); assertEquals("The app was started again", old.exitReason); assertTrue(old.counted());
        var gone = bought(c -> { }, 1).last(); var next = new Market(); next.t = next.t.plusSeconds(86_400); next.e.restore(new ArrayList<>(List.of(gone)), List.of(), next.t); assertEquals("UNSURE", gone.quality);
    }
    @Test void theHoursAndNewsPauses() {
        var m = new Market(c -> c.blackouts = "2026-12-30 10:05-10:10"); m.t = Instant.parse("2026-12-30T03:47:00Z"); m.step(0, 0); assertTrue(m.m().why.contains("9:20"), m.m().why); var k = m.k; assertEquals("10:05-10:10", k.blackout(Instant.parse("2026-12-30T04:36:00Z"))); assertNull(k.blackout(Instant.parse("2026-12-30T04:41:00Z"))); assertNull(k.blackout(Instant.parse("2026-12-31T04:36:00Z")));
        m.t = Instant.parse("2026-12-30T09:41:00Z"); m.step(0, 0); assertTrue(m.m().why.contains("No new trades after"), m.m().why); m.e.eventToday = s -> "Budget day"; m.t = Instant.parse("2026-12-30T05:00:00Z"); m.step(0, 0); assertEquals("Budget day", m.m().why);
    }
    @Test void aReplayGivesTheSameDayAgain() { var a = bought(c -> { }, 1); var b = bought(c -> { }, 1); for (int i = 0; i < 400; i++) { a.step(0.2, i % 90 < 30 ? 1 : 0); b.step(0.2, i % 90 < 30 ? 1 : 0); } assertEquals(a.e.trades.size(), b.e.trades.size()); for (int i = 0; i < a.e.trades.size(); i++) { assertEquals(a.e.trades.get(i).id, b.e.trades.get(i).id); assertEquals(a.e.trades.get(i).netInr, b.e.trades.get(i).netInr, 1e-9); } }

    /* ---------- contracts and results ---------- */
    @Test void neverAnOptionThatExpiresToday() {
        var all = new ArrayList<NseOptionsController.Contract>(); for (var e : List.of("2026-12-30", "2027-01-05", "2027-01-12")) for (int s = 24_000; s <= 26_000; s += 50) for (var ty : List.of("CE", "PE")) all.add(new NseOptionsController.Contract(e + s + ty, IX, "NIFTY", ty, e, s, 65, new BigDecimal("0.05")));
        var p = LuckDesk.plan(IX, FUT, all, 25_010, LocalDate.of(2026, 12, 30), true, 1); assertEquals(24, p.options().size()); assertTrue(p.options().stream().allMatch(c -> c.expiry().equals("2027-01-05") && Math.abs(c.strike() - 25_010) <= 320), p.options().toString()); assertEquals("NIFTY", p.symbol()); assertNull(LuckDesk.plan(IX, null, all, 25_010, LocalDate.of(2026, 12, 30), true, 1)); assertNull(LuckDesk.plan(IX, FUT, all, 0, LocalDate.of(2026, 12, 30), true, 1));
    }
    @Test void theProofNeedsBothKindsOfMarket() {
        var l = new ArrayList<LuckTrade>(); for (int i = 0; i < 120; i++) { var t = new LuckTrade(); t.status = "CLOSED"; t.quality = "CHECKED"; t.market = i % 3 == 0 ? "Choppy" : "Trend"; t.netInr = i % 3 == 0 ? -10 : 50; t.openedAt = Instant.parse("2026-12-01T05:00:00Z").plusSeconds(86_400L * (i % 12)); t.closedAt = t.openedAt.plusSeconds(60); l.add(t); }
        var p = LuckStats.proof(l, new LuckConfig()); assertEquals(5, p.size()); assertTrue(p.get(0).ok() && p.get(1).ok() && p.get(2).ok() && p.get(3).ok()); assertFalse(p.get(4).ok(), "loses in a choppy market"); var s = LuckStats.of("x", l); assertEquals(80, s.won()); assertEquals(80 * 50 - 400, s.netInr(), 1e-9); l.get(0).quality = "UNSURE"; assertEquals(119, LuckStats.of("x", l).trades());
    }
}
