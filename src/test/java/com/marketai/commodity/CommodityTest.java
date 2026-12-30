package com.marketai.commodity;

import com.fasterxml.jackson.databind.*;
import com.marketai.audit.Ohlcv;
import com.marketai.notice.Notices;
import com.marketai.phase4.NoJournal;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class CommodityTest {
    static final CommoditySpec CRUDE = CommoditySpec.of("CRUDE"), PLAIN = new CommoditySpec("X", "Plain", List.of("X"), 10_000, 0.01, "1", "per unit", "");
    static final Instant T = Instant.parse("2026-12-29T05:00:00Z");   // Tuesday 10:30 IST

    static PaperTrade trade(int side, double entry, double stop, double target) {
        var t = new PaperTrade(); t.id = "T"; t.commodity = "X"; t.name = "Plain"; t.side = side; t.entry = t.best = t.last = entry; t.stop = t.initialStop = stop; t.target = target; t.risk = side * (entry - stop); t.perPoint = 10_000; t.openedAt = T; return t;
    }
    static CommodityConfig free() { var k = new CommodityConfig(); k.slippageTicks = 0; return k; }
    static Instant at(int minute) { return T.plusSeconds(60L * minute); }

    /** Buy at 100, stop 99: the stop goes to 100 at 102, the target is 103 (1 to 3, as asked for on 29 Dec 2026). */
    @Test void buyMovesTheStopToTheEntryAtTwoTimesTheRiskAndTakesTheProfitAtThree() {
        var k = free(); assertEquals(3, k.targetR, 1e-9); assertEquals(2, k.breakEvenR, 1e-9); var t = trade(1, 100, 99, 103);
        assertTrue(TradeManager.price(t, 101.99, at(1), k, PLAIN).isEmpty()); assertEquals(99, t.stop, 1e-9);
        assertEquals("STOP", TradeManager.price(t, 102, at(2), k, PLAIN).get(0).kind()); assertEquals(100, t.stop, 1e-9); assertTrue(t.open(), "it must not close at 102");
        assertEquals(1, t.stops.size()); assertEquals(99, t.stops.get(0).from, 1e-9); assertEquals(100, t.stops.get(0).to, 1e-9);
        TradeManager.price(t, 102.5, at(3), k, PLAIN); assertEquals(100, t.stop, 1e-9); assertTrue(t.open());
        TradeManager.price(t, 103.2, at(4), k, PLAIN); assertEquals("Target reached", t.exitReason); assertEquals(103, t.exit, 1e-9); assertEquals(3, t.r, 1e-9); assertEquals(30_000, t.grossInr, 1e-6); assertTrue(t.netInr < t.grossInr, "costs are taken off");
    }
    @Test void backToTheEntryIsASmallLossBecauseOfCosts() {
        var k = free(); var t = trade(1, 100, 99, 105); TradeManager.price(t, 103.4, at(1), k, PLAIN); TradeManager.price(t, 100, at(2), k, PLAIN);
        assertEquals("Back at the entry price", t.exitReason); assertEquals(0, t.grossInr, 1e-9); assertTrue(t.netInr < 0);
    }
    @Test void sellIsTheSameUpsideDown() {
        var k = free(); var t = trade(-1, 100, 101, 95); TradeManager.price(t, 97, at(1), k, PLAIN); assertEquals(100, t.stop, 1e-9); assertTrue(t.open());
        TradeManager.price(t, 95, at(2), k, PLAIN); assertEquals("Target reached", t.exitReason); assertEquals(50_000, t.grossInr, 1e-6);
        var s = trade(-1, 100, 101, 95); TradeManager.price(s, 101.5, at(1), k, PLAIN); assertEquals("Stop hit", s.exitReason); assertEquals(101.5, s.exit, 1e-9, "a jump past the stop is filled at the worse price");
    }
    @Test void trailingNeverMovesAStopBack() {
        var k = free(); k.trailFromR = 3.5; k.trailGapR = 2; var t = trade(1, 100, 99, 105);
        TradeManager.price(t, 104, at(1), k, PLAIN); assertEquals(102, t.stop, 1e-9); TradeManager.price(t, 103, at(2), k, PLAIN); assertEquals(102, t.stop, 1e-9);
        TradeManager.price(t, 102, at(3), k, PLAIN); assertEquals("Trailing stop hit", t.exitReason); assertEquals(2, t.r, 1e-9);
    }
    @Test void insideOneCandleTheWorseOrderIsTaken() {
        var k = free(); var t = trade(1, 100, 99, 105); TradeManager.candle(t, 100, 106, 98.9, 105, at(5), k, PLAIN); assertEquals("Stop hit", t.exitReason);
        var u = trade(1, 100, 99, 105); TradeManager.candle(u, 98, 98.5, 97, 98, at(5), k, PLAIN); assertEquals(98, u.exit, 1e-9, "opened below the stop");
        var v = trade(1, 100, 99, 105); TradeManager.candle(v, 100, 103.5, 99.5, 99.8, at(5), k, PLAIN); assertEquals("Back at the entry price", v.exitReason);
    }

    @Test void costsOfOneCrudeLot() {
        /* 5,000 in and out: 5 lakh each way. 20+20 brokerage, 21 exchange, 1 SEBI, GST 11.16, 50 transaction tax, 10 stamp */
        assertEquals(133.16, Risk.costs(CRUDE, new CommodityConfig(), 5000, 5000), 0.01);
    }
    @Test void moneyRules() {
        var k = new CommodityConfig(); var ok = Risk.trade(CRUDE, k, 1, 5000, 4980, 5100); assertTrue(ok.stream().allMatch(Check::passed), ok.toString());
        assertFalse(Risk.trade(CRUDE, k, 1, 5000, 4960, 5200).stream().allMatch(Check::passed), "over the money limit");
        assertFalse(Risk.trade(CRUDE, k, 1, 5000, 4980, 5050).stream().allMatch(Check::passed), "only 1 to 2.5");
        assertFalse(Risk.trade(CRUDE, k, 1, 5000, 5010, 5100).stream().allMatch(Check::passed), "stop on the wrong side");
        assertFalse(Risk.trade(CRUDE, k, 1, 5000, 4997, 5015).stream().allMatch(Check::passed), "costs eat too much of a tiny stop");
    }
    static PaperTrade done(String id, double net, int minutesAgo) { var t = new PaperTrade(); t.commodity = id; t.status = "CLOSED"; t.netInr = net; t.grossInr = net; t.costsInr = 0.0; t.r = net / 1000; t.exitReason = net > 0 ? "Target reached" : "Stop hit"; t.openedAt = at(-minutesAgo - 5); t.closedAt = at(-minutesAgo); return t; }
    static boolean fails(List<Check> l, String name) { return l.stream().anyMatch(c -> c.name().equals(name) && !c.passed()); }
    @Test void dayRules() {
        var k = new CommodityConfig(); assertTrue(Risk.day(CRUDE, k, List.of(), T, 2500).stream().allMatch(Check::passed));
        assertTrue(fails(Risk.day(CRUDE, k, List.of(done("GOLD", -3500, 60), done("ZINC", -2600, 90)), T, 100), "Daily loss limit"));
        assertTrue(fails(Risk.day(CRUDE, k, List.of(done("GOLD", -4000, 60)), T, 2500), "Daily loss limit"), "a new loss must still fit");
        assertTrue(fails(Risk.day(CRUDE, k, List.of(done("CRUDE", -100, 10)), T, 100), "Pause after a loss")); assertFalse(fails(Risk.day(CRUDE, k, List.of(done("GOLD", -100, 10)), T, 100), "Pause after a loss"));
        var open = trade(1, 5000, 4980, 5100); open.commodity = "CRUDE"; assertTrue(fails(Risk.day(CRUDE, k, List.of(open), T, 100), "One lot, no open trade"));
        var three = List.of(done("CRUDE", 10, 60), done("CRUDE", 10, 90), done("CRUDE", 10, 120)); assertTrue(fails(Risk.day(CRUDE, k, three, T, 100), "Number of trades"));
    }
    @Test void results() {
        var s = CommodityStats.of("All", List.of(done("A", -1000, 40), done("A", 3000, 30), done("A", -500, 20), done("A", -500, 10)), 40);
        assertEquals(4, s.trades()); assertEquals(25, s.winPct(), 1e-9); assertEquals(3000, s.avgProfit(), 1e-9); assertEquals(-2000.0 / 3, s.avgLoss(), 1e-9); assertEquals(1.5, s.profitFactor(), 1e-9); assertEquals(1000, s.drawdownInr(), 1e-9); assertEquals(250, s.perTradeInr(), 1e-9); assertFalse(s.goalMet());
        assertNull(CommodityStats.of("None", List.of(), 40).winPct());
    }

    /* ---------- signals ---------- */

    /** Made-up trading days, 09:00 to 23:30, with swings and changing volume. */
    static List<Ohlcv> days(long seed, int days, double start, double tick) {
        var r = new Random(seed); var l = new ArrayList<Ohlcv>(); double p = start, drift = 0; var d = LocalDate.of(2026, 11, 2);
        for (int n = 0; n < days; d = d.plusDays(1)) {
            if (d.getDayOfWeek().getValue() > 5) continue; n++;
            for (int m = 540; m < 1410; m += 5) {
                if (r.nextInt(25) == 0) drift = r.nextGaussian() * start * 0.0009; double o = p, c = o + drift + r.nextGaussian() * start * 0.0011, h = Math.max(o, c) + Math.abs(r.nextGaussian()) * start * 0.0004, w = Math.min(o, c) - Math.abs(r.nextGaussian()) * start * 0.0004;
                c = Math.round(c / tick) * tick; h = Math.ceil(h / tick) * tick; w = Math.floor(w / tick) * tick; p = c;
                l.add(new Ohlcv(d.atTime(m / 60, m % 60).atZone(MarketHours.IST).toInstant(), o, h, w, c, 200 + r.nextInt(600), 10_000 + 20 * r.nextInt(50)));
            }
        }
        return l;
    }
    static List<Ohlcv> upsideDown(List<Ohlcv> l, double k) { return l.stream().map(b -> new Ohlcv(b.time(), k - b.open(), k - b.low(), k - b.high(), k - b.close(), b.volume(), b.oi())).toList(); }

    @Test void buyAndSellRulesAreExactMirrors() {
        var k = new CommodityConfig(); k.longRetest = true; int seen = 0, ready = 0;
        for (long seed = 1; seed <= 6; seed++) {
            var a = days(seed, 12, 5000, 1); var x = new Series(a, 50); var y = new Series(upsideDown(a, 10_000), 50);
            for (int i = 130; i < x.n; i++) {
                var b = EmaFibStrategy.look(x, i, 1, k, CRUDE); var s = EmaFibStrategy.look(y, i, -1, k, CRUDE); assertEquals(b.state(), s.state(), "candle " + i + ": " + b.text() + " / " + s.text());
                if (b.stop() > 0) { seen++; assertEquals(10_000 - b.stop(), s.stop(), 1e-6); assertEquals(10_000 - b.target(), s.target(), 1e-6); } if (b.ready()) ready++;
            }
        }
        assertTrue(seen > 100 && ready > 0, seen + " signals, " + ready + " complete");
    }
    @Test void sellWaitsForTheRetest() {
        var k = new CommodityConfig(); int waits = 0, ready = 0;
        for (long seed = 1; seed <= 20; seed++) {
            var z = new Series(days(seed, 12, 5000, 1), 50);
            for (int i = 130; i < z.n; i++) {
                var d = EmaFibStrategy.look(z, i, -1, k, CRUDE); if (d.state() == EmaFibStrategy.State.WAIT) waits++;
                if (!d.ready()) continue; ready++; int x = i; while (!z.at[x].equals(d.crossAt())) x--; boolean away = false, touched = false;
                for (int j = x; j <= i; j++) { if (away && z.h[j] >= z.ema[j] - 0.15 * z.atr[i]) touched = true; if (z.ema[j] - z.l[j] >= 0.5 * z.atr[i]) away = true; assertTrue(z.c[j] < z.ema[j], "it closed above the line in between"); }
                assertTrue(i > x, "never on the cross itself"); assertTrue(touched, "no retest"); assertTrue(d.stop() > z.ema[i], "the stop is above the line");
            }
        }
        assertTrue(waits > 100 && ready > 3, waits + " waits, " + ready + " ready");
    }
    @Test void everyReadySignalKeepsThePromises() {
        var k = new CommodityConfig(); int n = 0;
        for (long seed = 1; seed <= 25; seed++) {
            var z = new Series(days(seed, 12, 5000, 1), 50);
            for (int i = 130; i < z.n; i++) for (int side : new int[]{1, -1}) {
                var d = EmaFibStrategy.look(z, i, side, k, CRUDE); if (!d.ready()) continue; n++;
                double risk = side * (d.price() - d.stop()); assertTrue(risk > 0); assertTrue(side * (d.target() - d.price()) >= 3 * risk - 1e-6); assertTrue(d.fib().depth() >= 0.36 && d.fib().depth() <= 0.81); assertEquals(0, d.stop() % 1, 1e-9);
                double worst = side > 0 ? Double.MAX_VALUE : 0; for (int j = i - 4; j <= i; j++) worst = side > 0 ? Math.min(worst, z.l[j]) : Math.max(worst, z.h[j]); assertTrue(side * (worst - d.stop()) > 0, "the stop is behind the last low or high");
            }
        }
        assertTrue(n > 10, n + " signals");
    }
    @Test void fibonacciLevels() {
        var f = new Fibonacci(100, 200, 150, 0.5, 0, 1); assertEquals(161.8, f.levels().get("38.2%"), 1e-9); assertEquals(138.2, f.levels().get("61.8%"), 1e-9); assertEquals(261.8, f.levels().get("161.8%"), 1e-9);
        var s = new Fibonacci(200, 100, 150, 0.5, 0, 1); assertEquals(138.2, s.levels().get("38.2%"), 1e-9); assertEquals(38.2, s.levels().get("161.8%"), 1e-9);
    }
    @Test void missingDataNeverGivesASignal() {
        var k = new CommodityConfig(); assertEquals(EmaFibStrategy.State.NONE, EmaFibStrategy.look(new Series(days(1, 1, 5000, 1).subList(0, 40), 50), 39, 1, k, CRUDE).state());
        for (long seed = 1; seed <= 10; seed++) { var z = new Series(days(seed, 10, 5000, 1).stream().map(b -> new Ohlcv(b.time(), b.open(), b.high(), b.low(), b.close(), 0, 0)).toList(), 50); for (int i = 0; i < z.n; i++) for (int side : new int[]{1, -1}) assertFalse(EmaFibStrategy.look(z, i, side, k, CRUDE).ready(), "no volume, no signal"); }
    }

    /* ---------- history test ---------- */

    @Test void historyTestIsHonest() {
        var k = new CommodityConfig(); k.maxRisk = 6000; k.dailyLoss = 20_000; var inv = new InventoryWatch(k, u -> ""); int trades = 0;
        for (long seed = 1; seed <= 12; seed++) {
            var a = days(seed, 20, 5000, 1); var full = CommodityBacktest.run(CRUDE, 5, a, k, inv); trades += full.stats().trades();
            assertEquals(20, full.days()); assertEquals(full.signals(), full.refused() + full.stats().trades()); assertEquals(full.stats().grossInr() - full.stats().costsInr(), full.stats().netInr(), 1e-6);
            /* what comes later must not change what happened before: the signals of the first 10 days are the same */
            var z = new Series(a, 50); var half = new Series(a.subList(0, a.size() / 2), 50); for (int i = 130; i < half.n; i += 7) for (int side : new int[]{1, -1}) { var p = EmaFibStrategy.look(z, i, side, k, CRUDE); var q = EmaFibStrategy.look(half, i, side, k, CRUDE); assertEquals(p.state(), q.state()); assertEquals(p.stop(), q.stop(), 1e-9); }
        }
        assertTrue(trades > 5, trades + " trades");
    }

    /* ---------- reports, hours, data ---------- */

    static Instant ny(String s) { return LocalDateTime.parse(s).atZone(MarketHours.NY).toInstant(); }
    @Test void reportDates() {
        var c = new InventoryCalendar(new CommodityConfig());
        assertEquals(ny("2026-12-31T10:30"), c.next("gas", ny("2026-12-28T09:00"))); assertEquals(ny("2026-12-23T12:00"), c.last("gas", ny("2026-12-28T09:00")), "Christmas week was a Wednesday"); assertEquals("21:00", InventoryWatch.clock(ny("2026-12-31T10:30"))); assertEquals("20:00", InventoryWatch.clock(ny("2027-07-15T10:30")), "one hour earlier in the US summer");
        assertEquals(ny("2026-12-30T10:30"), c.next("oil", ny("2026-12-28T09:00"))); assertEquals(ny("2027-01-21T12:00"), c.next("oil", ny("2027-01-18T09:00")), "holiday week"); assertEquals(ny("2027-01-13T10:30"), c.last("oil", ny("2027-01-20T18:00")), "not yet out on the usual Wednesday");
        assertEquals(LocalDate.of(2026, 12, 18), InventoryCalendar.weekEnding(ny("2026-12-23T12:00"))); assertEquals(LocalDate.of(2026, 12, 25), InventoryCalendar.weekEnding(ny("2026-12-31T10:30"))); assertEquals(LocalDate.of(2026, 11, 6), InventoryCalendar.weekEnding(ny("2026-11-13T10:30")));
        var k = new CommodityConfig(); k.oilDates = "2027-03-03=2027-03-04T11:00, nonsense"; assertEquals(ny("2027-03-04T11:00"), new InventoryCalendar(k).next("oil", ny("2027-03-02T09:00")));
        for (var s : List.of("for week ending December 25, 2026 |", "\"STUB_1\",\"STUB_2\",\"12/25/26\",\"12/18/26\"", "\"current_week\":\"2026-Dec-25\"", "week ending 2026-12-25")) assertTrue(InventoryCalendar.names(s, LocalDate.of(2026, 12, 25)), s);
        assertFalse(InventoryCalendar.names("12/25/2612 and 112/25/26", LocalDate.of(2026, 12, 25))); assertFalse(InventoryCalendar.names("week ending December 18, 2026", LocalDate.of(2026, 12, 25)));
    }
    @Test void noNewTradesUntilTheReportIsConfirmed() {
        var page = new String[]{"for week ending December 18, 2026"}; var w = new InventoryWatch(new CommodityConfig(), u -> { if (page[0] == null) throw new IllegalStateException("down"); return page[0]; }); var out = ny("2026-12-31T10:30");
        var before = out.minusSeconds(3600); assertEquals("WAITING", w.state("gas", before).state()); w.check("gas", before); assertTrue(w.state("gas", before).clear(), "last week's report is confirmed");
        assertEquals("SOON", w.state("gas", out.minusSeconds(29 * 60)).state()); w.check("gas", out.plusSeconds(60)); assertEquals("JUST_OUT", w.state("gas", out.plusSeconds(60)).state());
        var later = out.plusSeconds(40 * 60); var v = w.state("gas", later); assertEquals("WAITING", v.state()); assertTrue(v.text().contains("older numbers"), v.text());
        page[0] = null; w.check("gas", out.plusSeconds(3000)); assertTrue(w.state("gas", later.plusSeconds(900)).text().contains("could not be read"));
        page[0] = "{\"current_week\":\"2026-Dec-25\",\"series\":[{\"name\":\"total lower 48 states\",\"value\":3600,\"net change\":-112}]}"; w.check("gas", out.plusSeconds(3700)); v = w.state("gas", out.plusSeconds(3701)); assertTrue(v.clear()); assertEquals("Change −112 billion cubic feet", v.value());
        assertFalse(w.state("oil", later).clear()); assertTrue(w.confirmedByYou("oil", later).clear()); assertFalse(w.window("oil", ny("2026-12-30T10:20")).passed()); assertTrue(w.window("", out).passed());
    }
    @Test void usOpenInIndianTime() {
        assertEquals("20:00", InventoryWatch.clock(MarketHours.usOpen(LocalDate.of(2026, 12, 29)))); assertEquals("19:00", InventoryWatch.clock(MarketHours.usOpen(LocalDate.of(2027, 7, 6)))); assertNull(MarketHours.usOpen(LocalDate.of(2027, 7, 5)), "holiday");
        var k = new CommodityConfig(); var w = MarketHours.global(LocalDate.of(2026, 12, 29), k); assertEquals("19:45", InventoryWatch.clock(w.from())); assertEquals("21:00", InventoryWatch.clock(w.to())); k.globalWindow = "19:30-20:30"; assertEquals("20:30", InventoryWatch.clock(MarketHours.global(LocalDate.of(2026, 12, 29), k).to())); k.globalWindow = "off"; assertNull(MarketHours.global(LocalDate.of(2026, 12, 29), k).from());
    }
    static final ObjectMapper J = new ObjectMapper();
    @Test void readsUpstoxAnswers() throws Exception {
        var d = LocalDate.of(2026, 12, 29); long a = d.atTime(9, 0).atZone(MarketHours.IST).toInstant().toEpochMilli(), b = d.atTime(23, 55).atZone(MarketHours.IST).toInstant().toEpochMilli();
        var h = CommodityData.hours(J.readTree("{\"status\":\"success\",\"data\":[{\"exchange\":\"NSE\",\"start_time\":1,\"end_time\":2},{\"exchange\":\"MCX\",\"start_time\":" + a + ",\"end_time\":" + b + "}]}"), d); assertTrue(h.confirmed()); assertEquals("23:55", InventoryWatch.clock(h.close()));
        var shut = CommodityData.hours(J.readTree("{\"status\":\"success\",\"data\":[]}"), d); assertNull(shut.open()); assertFalse(shut.trading(T));
        var q = CommodityData.quotes(J.readTree("{\"status\":\"success\",\"data\":{\"MCX_FO:CRUDE\":{\"instrument_token\":\"MCX_FO|1\",\"last_price\":5000,\"volume\":10,\"oi\":20,\"last_trade_time\":\"" + T.toEpochMilli() + "\",\"depth\":{\"buy\":[{\"price\":4999}],\"sell\":[{\"price\":5001}]}}}}"), T).get("MCX_FO|1"); assertTrue(q.fresh(T, 10)); assertEquals(0.04, q.spreadPct(), 1e-9); assertFalse(q.fresh(T.plusSeconds(60), 600));
        long near = d.plusDays(3).atTime(23, 0).atZone(MarketHours.IST).toInstant().toEpochMilli(), next = d.plusDays(30).atTime(23, 0).atZone(MarketHours.IST).toInstant().toEpochMilli();
        String f = "{\"segment\":\"MCX_FO\",\"instrument_type\":\"FUT\",\"asset_symbol\":\"%s\",\"trading_symbol\":\"%s FUT\",\"instrument_key\":\"%s\",\"expiry\":%d,\"lot_size\":%d}";
        var all = J.readTree("[" + String.join(",", String.format(f, "CRUDEOIL", "CRUDEOIL", "K1", near, 100), String.format(f, "CRUDEOIL", "CRUDEOIL", "K2", next, 100), String.format(f, "CRUDEOILM", "CRUDEOILM", "K3", next, 10), String.format(f, "GOLDM", "GOLDM", "K4", next, 1), String.format(f, "NATGASMINI", "NATGASMINI", "K5", next, 1250)) + "]");
        var c = CommodityData.pick(all, d, 5); assertEquals("K2", c.get("CRUDE").key(), "the contract that ends in 3 days is skipped"); assertEquals("K4", c.get("GOLD").key()); assertNull(c.get("ZINC")); assertNull(c.get("CRUDE").warning()); assertNotNull(c.get("NATGAS").warning(), "a different lot size is shown");
    }
    @Test void buildup() {
        var k = new CommodityConfig(); var up = new ArrayList<Ohlcv>(); for (int i = 0; i < 60; i++) up.add(new Ohlcv(at(5 * i), 100 + i * .1, 100.3 + i * .1, 99.9 + i * .1, 100.1 + i * .1, i > 50 ? 200 : 100, 1000 + i * 10));
        var b = Buildup.read(new Series(up, 50), 59, k); assertEquals("Long buildup", b.kind()); assertTrue(b.clear()); assertEquals("Short buildup", Buildup.read(new Series(upsideDown(up, 200), 50), 59, k).kind());
        assertEquals("Short covering", Buildup.read(new Series(up.stream().map(x -> new Ohlcv(x.time(), x.open(), x.high(), x.low(), x.close(), x.volume(), 3000 - x.oi())).toList(), 50), 59, k).kind()); assertEquals("Not known yet", Buildup.read(new Series(up.stream().map(x -> new Ohlcv(x.time(), x.open(), x.high(), x.low(), x.close(), 1, 0)).toList(), 50), 59, k).kind());
    }

    /* ---------- the desk ---------- */

    static final class Tick extends Clock { Instant now; Tick(Instant t) { now = t; } @Override public ZoneId getZone() { return ZoneOffset.UTC; } @Override public Clock withZone(ZoneId z) { return this; } @Override public Instant instant() { return now; } }
    record Desk(CommodityDesk desk, Tick clock, Notices notices, CommodityConfig k) { }
    static Desk desk() { return desk(EmaFibStrategy.ID); }
    static Desk desk(String rule) { return desk(rule, 5); }
    static Desk desk(String rule, int frame) { var k = new CommodityConfig(); k.strategy = rule; k.frame = frame; k.maxRisk = 9000; k.dailyLoss = 30_000; k.portfolioOpenRisk = 30_000; k.portfolioCapital = 10_000_000; k.portfolioMaxDrawdown = 100_000; k.globalWindow = "off"; var c = new Tick(T); var n = new Notices(new NoJournal()); var w = new InventoryWatch(k, u -> ""); var d = new CommodityDesk(k, new CommodityData(null, null, null), w, new PaperBroker(k), n, null, new NoJournal(), c); d.catchUp(T); return new Desk(d, c, n, k); }
    static CommodityBroker.Quote quote(double p, Instant now) { return new CommodityBroker.Quote(p, p - 1, p + 1, 1000, 1000, now, now, 1001, 1001, new Depth(List.of(new Depth.Level(p-1,1001)),List.of(new Depth.Level(p+1,1001)))); }

    @Test void oneLotAtTheBestPriceIsEnoughToFill() {
        var b = new PaperBroker(new CommodityConfig()); java.util.function.BiFunction<Integer, double[], CommodityBroker.Fill> f = (age, qty) -> b.open(CRUDE, 1, new CommodityBroker.Quote(5000, 4999, 5001, 7702, 6397, T.minusSeconds(age), T, qty[0], qty[1]), T);
        assertNull(f.apply(5, new double[]{1, 1}).problem(), "MCX counts quantity in lots"); assertNull(f.apply(40, new double[]{0, 2}).problem(), "a buyer needs a seller; 40 seconds without a trade is normal in a mini contract");
        assertNotNull(f.apply(5, new double[]{3, 0}).problem()); assertNotNull(f.apply(70, new double[]{9, 9}).problem());
    }
    @Test void deskOpensOnceManagesAndLogs() {
        int opened = 0, refused = 0;
        for (long seed = 1; seed <= 30 && opened < 5; seed++) {
            var bars = days(seed, 12, 5000, 1); var x = desk(); var l = x.desk().live("CRUDE"); l.contract = new CommodityData.Contract("CRUDE", "K", "CRUDEOIL FUT", LocalDate.of(2027, 1, 19), 100, 1, null, 1);
            for (int i = 200; i < bars.size() && x.desk().state().trades.isEmpty(); i++) {
                var end = bars.get(i).time().plusSeconds(300); x.clock().now = end.plusSeconds(4); var d = end.atZone(MarketHours.IST).toLocalDate(); x.desk().hours(new MarketHours.Day(d, d.atTime(9, 0).atZone(MarketHours.IST).toInstant(), d.atTime(23, 30).atZone(MarketHours.IST).toInstant(), true, ""));
                if (l.series == null) for (var t : List.of("gas", "oil")) x.desk().confirmReport(t); if (i % 100 == 0) for (var t : List.of("gas", "oil")) x.desk().confirmReport(t);
                l.quote = quote(bars.get(i).close(), x.clock().now); x.desk().take(CRUDE, l, bars.subList(Math.max(0, i - 400), i + 1), x.clock().now);
            }
            refused += x.desk().state().refusals.size(); if (x.desk().state().trades.isEmpty()) continue; opened++;
            var t = x.desk().state().trades.get(0); int same = x.desk().state().trades.size(); x.desk().look(CRUDE, l, x.clock().now); assertEquals(same, x.desk().state().trades.size(), "the same cross never gives a second trade");
            assertEquals(1, t.lots); assertTrue(t.checks.stream().allMatch(Check::passed)); assertTrue(t.side * (t.target - t.entry) >= 3 * t.risk - 1e-6); assertFalse(t.why.isBlank()); assertFalse(t.fibonacci.isEmpty());
            var now = x.clock().now.plusSeconds(10); x.desk().onQuotes(Map.of("K", quote(t.entry + t.side * (Math.ceil(2 * t.risk) + 1), now)), now); assertEquals(t.entry, t.stop, 1e-9); assertTrue(t.open());
            var old = new CommodityBroker.Quote(t.entry - t.side * 50, 1, 2, 1, 1, now.minusSeconds(900), now); x.desk().onQuotes(Map.of("K", old), now); assertTrue(t.open(), "an old price closes nothing");
            now = now.plusSeconds(5); x.desk().onQuotes(Map.of("K", quote(t.target + t.side * 2, now)), now); assertEquals("Target reached", t.exitReason);
            assertTrue(x.notices().view(50).toString().length() > 0); x.clock().now = now; var v = x.desk().view(); assertEquals(4, ((List<?>) v.get("cards")).size()); assertTrue(((List<?>) x.desk().chart("CRUDE").get("candles")).size() > 100);
        }
        assertTrue(opened >= 3, opened + " opened"); assertTrue(refused > 0, "refused signals are logged");
    }
    @Test void aBlockedSignalIsLoggedWithItsReason() {
        int seen = 0; for (long seed = 1; seed <= 20 && seen == 0; seed++) {
            var bars = days(seed, 12, 5000, 1); var x = desk(); var l = x.desk().live("CRUDE"); l.contract = new CommodityData.Contract("CRUDE", "K", "CRUDEOIL FUT", LocalDate.of(2027, 1, 19), 100, 1, null, 1);
            for (int i = 200; i < bars.size(); i++) { var end = bars.get(i).time().plusSeconds(300); x.clock().now = end.plusSeconds(4); var d = end.atZone(MarketHours.IST).toLocalDate(); x.desk().hours(new MarketHours.Day(d, d.atTime(9, 0).atZone(MarketHours.IST).toInstant(), d.atTime(23, 30).atZone(MarketHours.IST).toInstant(), true, "")); l.quote = quote(bars.get(i).close(), x.clock().now); x.desk().take(CRUDE, l, bars.subList(Math.max(0, i - 400), i + 1), x.clock().now); }
            assertTrue(x.desk().state().trades.isEmpty(), "the crude report was never confirmed"); for (var r : x.desk().state().refusals) { assertTrue(r.reason.contains("Inventory report"), r.reason); seen++; } assertEquals(x.desk().state().refusals.size(), x.desk().state().refusals.stream().map(r -> r.key).distinct().count(), "one line per cross");
        }
        assertTrue(seen > 0);
    }
    @Test void closesAtTheEndOfTheDayAndCatchesUpAfterABreak() {
        var x = desk(); var d = LocalDate.of(2026, 12, 29); x.desk().hours(new MarketHours.Day(d, d.atTime(9, 0).atZone(MarketHours.IST).toInstant(), d.atTime(23, 55).atZone(MarketHours.IST).toInstant(), true, ""));
        var t = trade(1, 5000, 4980, 5100); t.commodity = "CRUDE"; t.contractKey = "K"; t.perPoint = 100; t.frame = 5; x.desk().state().trades.add(t); var late = d.atTime(23, 41).atZone(MarketHours.IST).toInstant(); x.desk().onQuotes(Map.of("K", quote(5010, late)), late); assertEquals("End of the trading day", t.exitReason); assertEquals(5008, t.exit, 1e-9);
        var u = trade(1, 5000, 4980, 5100); u.commodity = "CRUDE"; u.contractKey = "K"; u.perPoint = 100; u.frame = 5; x.desk().replay(u, List.of(new Ohlcv(at(-5), 5000, 5001, 4900, 5000, 1, 1), new Ohlcv(at(5), 5000, 5070, 4995, 5065, 1, 1), new Ohlcv(at(10), 5060, 5061, 4990, 4995, 1, 1)), at(60)); assertEquals("Back at the entry price", u.exitReason, "candles before the trade do not count");
        var w = trade(1, 5000, 4980, 5100); w.commodity = "CRUDE"; w.contractKey = "K"; w.perPoint = 100; w.frame = 5; x.desk().replay(w, List.of(new Ohlcv(at(5), 5000, 5020, 4995, 5015, 1, 1)), at(60 * 24)); assertFalse(w.open()); assertTrue(w.exitReason.startsWith("End of the trading day")); assertEquals(d, w.closedAt.atZone(MarketHours.IST).toLocalDate());
    }
    @Test void aRealMoneyBrokerIsRefused() {
        var k = new CommodityConfig(); var real = new CommodityBroker() { public boolean realMoney() { return true; } public Fill open(CommoditySpec s, int side, Quote q, Instant now) { return null; } };
        assertThrows(IllegalStateException.class, () -> new CommodityDesk(k, null, new InventoryWatch(k, u -> ""), real, null, null, new NoJournal(), Clock.systemUTC()));
        k.mode = "live"; assertFalse(k.paper()); var b = new PaperBroker(k); assertNull(b.open(CRUDE, 1, null, T).price()); assertNull(b.open(CRUDE, 1, new CommodityBroker.Quote(5000, 4950, 5050, 1, 1, T, T), T).price(), "too wide"); assertEquals(5002, b.open(CRUDE, 1, quote(5000, T), T).price(), 1e-9);
    }

    @Test void aCandleCountsOnlyWhenItNoLongerChanges() {
        var x = desk(); var l = x.desk().live("CRUDE"); var now = T.plusSeconds(312); var a = new Ohlcv(T, 7548, 7556, 7544, 7554, 71, 6156); var b = new Ohlcv(T, 7548, 7556, 7544, 7545, 75, 6156);
        assertFalse(x.desk().settled(l, List.of(a), now)); assertFalse(x.desk().settled(l, List.of(b), now), "it still changed"); assertTrue(x.desk().settled(l, List.of(b), now));
        assertFalse(x.desk().settled(l, List.of(new Ohlcv(now, 1, 1, 1, 1, 1, 1)), now), "a running candle is not a finished one"); l.tries = 10; assertTrue(x.desk().settled(l, List.of(a), now), "never waits for ever");
    }
    @Test void readsTheNewOilFile() throws Exception {
        var k = new CommodityConfig(); var file = "Release_Date,Date,Region,Sourcekey,Value,Suppression_Flag\r\n2026-12-23,2026-12-11,U.S.,WCESTUS1,420000.0,\r\n2026-12-23,2026-12-18,U.S.,WCESTUS1,417500.0,\r\n2026-12-23,2026-12-18,U.S.,WGTSTUS1,1.0,"; var w = new InventoryWatch(k, u -> file); var now = ny("2026-12-29T01:00");
        w.check("oil", now); var v = w.state("oil", now); assertTrue(v.clear(), v.text()); assertEquals("Change −2.5 million barrels", v.value());
        var late = ny("2026-12-30T11:30"); w.check("oil", late); assertFalse(w.state("oil", late).clear(), "after the next report the old file is not enough");
        assertTrue(k.oilUrls.contains("psw00.csv"));
        assertEquals("Change −101 billion cubic feet", w.value("gas", "{\"current_week\":\"2026-12-18\",\"series\":[{\"name\":\"total lower 48 states\",\"calculated\":{\"net_change\":-101}}]}"));
    }
    @Test void aLostConnectionIsNotALogout() {
        assertNull(CommodityData.loginProblem("VALID")); assertTrue(CommodityData.loginProblem("INVALID_OR_EXPIRED").startsWith("Log in")); assertTrue(CommodityData.loginProblem("UNVERIFIED").contains("cannot be reached"));
    }
}
