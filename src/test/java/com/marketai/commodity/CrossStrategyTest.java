package com.marketai.commodity;

import com.marketai.audit.Ohlcv;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.*;

import static com.marketai.commodity.EmaFibStrategy.State.*;
import static org.junit.jupiter.api.Assertions.*;

class CrossStrategyTest {
    static final CommoditySpec CRUDE = CommoditySpec.of("CRUDE");

    /** A quiet market below the line (candles of 10 points), then the given candles: open, high, low, close as points around 5,000. */
    static List<Ohlcv> bars(double unit, double base, double[]... tail) {
        var l = new ArrayList<Ohlcv>(); var t = Instant.parse("2026-12-28T03:30:00Z"); int warm = EmaFibStrategy.warmUp(new CommodityConfig()) + 30;
        for (int i = 0; i < warm; i++) { double m = i < warm - 20 ? 0 : -4, up = i % 2 == 0 ? 2 : -2; l.add(new Ohlcv(t.plusSeconds(300L * i), base + unit * (m - up), base + unit * (m + 5), base + unit * (m - 5), base + unit * (m + up), 100, 1000)); }
        for (var b : tail) l.add(new Ohlcv(t.plusSeconds(300L * l.size()), base + unit * b[0], base + unit * b[1], base + unit * b[2], base + unit * b[3], 100, 1000)); return l;
    }
    static EmaFibStrategy.Decision last(CommodityConfig k, double[]... tail) { var s = new Series(bars(1, 5000, tail), 50); return CrossStrategy.look(s, s.n - 1, 1, k, CRUDE); }
    static final double[] CROSS = {-3, 5, -4, 4}, STRONG = {4, 14.5, 3.5, 14}, DULL = {4, 8, 1, 5};

    @Test void theCrossingCandleAloneNeverBuys() { var d = last(new CommodityConfig(), CROSS); assertEquals(WAIT, d.state()); assertEquals(5004, d.stop(), 1e-9); assertEquals(d.at(), d.crossAt()); }

    @Test void aBullishCandleAfterTheCrossBuysWithTheStopAtTheCrossingClose() {
        var k = new CommodityConfig(); var d = last(k, CROSS, STRONG); assertEquals(READY, d.state(), d.text()); assertEquals(1, d.side()); assertEquals(5014, d.price(), 1e-9);
        assertEquals(5004, d.stop(), 1e-9, "the close of the crossing candle"); assertEquals(5044, d.target(), 1e-9, "1 to 3"); assertTrue(d.at().isAfter(d.crossAt()));
    }
    @Test void aDullCandleIsNotAConfirmation() { assertEquals(WAIT, last(new CommodityConfig(), CROSS, DULL).state()); }

    @Test void aPullbackThatTurnsUpAlsoConfirms() {
        /* away to 5,013, back to 5,004, then a rising candle that is no pattern of its own */
        var d = last(new CommodityConfig(), CROSS, new double[]{4, 13, 3, 9}, new double[]{9, 10, 3.5, 5.5}, new double[]{5.5, 11, 5, 8.6});
        assertEquals(READY, d.state(), d.text()); assertTrue(d.checks().get(1).text().contains("pulled back"), d.checks().toString()); assertEquals(5004, d.stop(), 1e-9);
    }
    @Test void aCloseBelowTheLineEndsTheSignal() {
        assertEquals(NONE, last(new CommodityConfig(), CROSS, DULL, new double[]{4, 5, -9, -8}).state());
        var again = last(new CommodityConfig(), CROSS, DULL, new double[]{4, 5, -9, -8}, new double[]{-8, 6, -9, 5}); assertEquals(WAIT, again.state(), "a new cross starts from the beginning"); assertEquals(5005, again.stop(), 1e-9);
    }
    @Test void entryOnTheStopOrTooCloseToItIsRefused() {
        var k = new CommodityConfig();
        var same = last(k, CROSS, new double[]{4, 7, 1, 2}, new double[]{1.5, 4.5, 1, 4}); assertEquals(REFUSED, same.state(), same.text()); assertEquals(same.price(), same.stop(), 1e-9); assertTrue(same.text().contains("not above the stop"), same.text());
        var close = last(k, CROSS, new double[]{4, 7, 1, 2}, new double[]{1.5, 6, 1, 5.5}); assertEquals(REFUSED, close.state(), close.text()); assertTrue(close.text().contains("Too close"), close.text());
        var ok = last(k, CROSS, STRONG); assertFalse(CrossStrategy.fillChecks(ok, 5004, k).get(0).ok(), "filled exactly at the stop"); assertFalse(CrossStrategy.fillChecks(ok, 5000, k).get(0).ok()); assertTrue(CrossStrategy.fillChecks(ok, 5015, k).stream().allMatch(Check::passed));
    }
    @Test void tooFarFromTheStopIsRefused() { var d = last(new CommodityConfig(), CROSS, new double[]{4, 71, 3, 70}); assertEquals(REFUSED, d.state()); assertTrue(d.text().contains("Too far"), d.text()); }

    @Test void theConfirmationMustComeInTime() {
        var k = new CommodityConfig(); var tail = new ArrayList<double[]>(); tail.add(CROSS); for (int i = 0; i < k.crossWait; i++) tail.add(DULL);
        var d = last(k, tail.toArray(new double[0][])); assertEquals(REFUSED, d.state()); assertTrue(d.text().contains("No bullish candle"), d.text());
        tail.add(STRONG); assertEquals(NONE, last(k, tail.toArray(new double[0][])).state(), "too late");
    }
    @Test void eachPattern() {
        java.util.function.Function<double[][], String> p = t -> { var s = new Series(bars(1, 5000, t), 50); return CrossStrategy.pattern(s, s.n - 1, 10); };
        assertEquals("Bullish engulfing candle", p.apply(new double[][]{{6, 7, 3, 4}, {4, 8, 3, 7}})); assertEquals("Hammer", p.apply(new double[][]{{4, 7, 3, 6}, {6, 7, 4, 7}, {7, 8.5, 1, 8}}));
        assertEquals("Morning star", p.apply(new double[][]{{12, 12, 5, 6}, {5, 6, 4, 5.5}, {5.5, 12, 5, 9.5}})); assertEquals("Strong bullish candle", p.apply(new double[][]{{4, 5, 3, 4.5}, STRONG})); assertNull(p.apply(new double[][]{{4, 5, 3, 4.5}, {14, 14.5, 3, 4}}), "a falling candle");
    }

    @Test void theBuyOnlyRulesNeverSellForAnyOfTheFour() {
        var k = new CommodityConfig(); assertEquals(CrossStrategy.REGIME, k.strategy); assertTrue(k.knownStrategy()); k.strategy = CrossStrategy.ID; assertTrue(k.knownStrategy()); assertEquals(4, CommoditySpec.ALL.size());
        for (var c : CommoditySpec.ALL) {
            double base = Map.of("NATGAS", 300.0, "GOLD", 140_000.0, "ZINC", 300.0, "CRUDE", 5000.0).get(c.id()), unit = c.tick(); var s = new Series(bars(unit, base, CROSS, STRONG), 50); int i = s.n - 1;
            var d = CrossStrategy.look(k.strategy, s, i, 1, k, c); assertEquals(READY, d.state(), c.id() + ": " + d.text()); assertEquals(s.c[i - 1], d.stop(), c.tick()); assertEquals(NONE, CrossStrategy.look(k.strategy, s, i, -1, k, c).state());
        }
    }
    @Test void everyReadySignalKeepsThePromisesAndNeverLooksAhead() {
        var k = new CommodityConfig(); int n = 0;
        for (long seed = 1; seed <= 12; seed++) {
            var a = CommodityTest.days(seed, 12, 5000, 1); var s = new Series(a, 50); var half = new Series(a.subList(0, a.size() / 2), 50);
            for (int i = 0; i < s.n; i++) {
                assertEquals(NONE, CrossStrategy.look(CrossStrategy.ID, s, i, -1, k, CRUDE).state()); var d = CrossStrategy.look(s, i, 1, k, CRUDE); if (i < half.n) assertEquals(d, CrossStrategy.look(half, i, 1, k, CRUDE)); if (!d.ready()) continue; n++;
                int x = i; while (!s.at[x].equals(d.crossAt())) x--; assertTrue(x < i && i - x <= k.crossWait); assertTrue(s.c[x] > s.ema[x] && s.c[x - 1] <= s.ema[x - 1]); for (int j = x; j <= i; j++) assertTrue(s.c[j] > s.ema[j]);
                assertEquals(s.c[x], d.stop(), CRUDE.tick()); assertTrue(d.price() - d.stop() >= 0.3 * d.atr() - 1e-6); assertTrue(d.target() - d.price() >= 3 * (d.price() - d.stop()) - CRUDE.tick());
            }
        }
        assertTrue(n > 20, n + " signals");
    }
    @Test void theDeskBuysOncePerCrossAndNeverSells() {
        int opened = 0; for (long seed = 1; seed <= 12; seed++) {
            var bars = CommodityTest.days(seed, 12, 5000, 1); var x = CommodityTest.desk(CrossStrategy.ID); var l = x.desk().live("CRUDE"); l.contract = new CommodityData.Contract("CRUDE", "K", "CRUDEOIL FUT", LocalDate.of(2027, 1, 19), 100, 1, null, 1);
            for (int i = 200; i < bars.size() && x.desk().state().trades.isEmpty(); i++) {
                var end = bars.get(i).time().plusSeconds(300); x.clock().now = end.plusSeconds(4); var d = end.atZone(MarketHours.IST).toLocalDate(); x.desk().hours(new MarketHours.Day(d, d.atTime(9, 0).atZone(MarketHours.IST).toInstant(), d.atTime(23, 55).atZone(MarketHours.IST).toInstant(), true, ""));
                if (l.series == null || i % 100 == 0) for (var t : List.of("gas", "oil")) x.desk().confirmReport(t);
                l.quote = CommodityTest.quote(bars.get(i).close(), x.clock().now); x.desk().take(CRUDE, l, bars.subList(Math.max(0, i - 400), i + 1), x.clock().now);
            }
            for (var r : x.desk().state().refusals) assertEquals(1, r.side); if (x.desk().state().trades.isEmpty()) continue; opened++;
            var t = x.desk().state().trades.get(0); assertEquals(1, t.side); assertEquals(CrossStrategy.VERSION, t.version); assertEquals(CrossStrategy.NAME, t.strategy); assertTrue(t.why.contains("Confirmation"), t.why); assertTrue(t.entry > t.initialStop && t.target - t.entry >= 3 * t.risk - 1);
            x.desk().look(CRUDE, l, x.clock().now); assertEquals(1, x.desk().state().trades.size(), "one cross, one trade");
        }
        assertTrue(opened > 0, "no trade opened");
    }
    /* ---------- selling: the same rule upside down ---------- */
    static List<Ohlcv> upsideDown(List<Ohlcv> l, double around) { return l.stream().map(b -> new Ohlcv(b.time(), 2 * around - b.open(), 2 * around - b.low(), 2 * around - b.high(), 2 * around - b.close(), b.volume(), b.oi())).toList(); }
    static EmaFibStrategy.Decision sell(CommodityConfig k, double[]... tail) { var s = new Series(upsideDown(bars(1, 5000, tail), 5000), 50); assertNotEquals(READY, CrossStrategy.look(CrossStrategy.CLOSE, s, s.n - 1, 1, k, CRUDE).state(), "never both ways at once"); return CrossStrategy.look(CrossStrategy.CLOSE, s, s.n - 1, -1, k, CRUDE); }
    @Test void aBearishCandleAfterTheCrossSells() {
        var k = new CommodityConfig(); var w = sell(k, CROSS); assertEquals(WAIT, w.state()); assertTrue(w.text().contains("closed below") && w.text().contains("bearish"), w.text());
        var d = sell(k, CROSS, STRONG); assertEquals(READY, d.state(), d.text()); assertEquals(-1, d.side()); assertEquals("Sell", d.word()); assertEquals(4986, d.price(), 1e-9); assertEquals(4996, d.stop(), 1e-9, "the close of the crossing candle"); assertEquals(4956, d.target(), 1e-9, "1 to 3");
        assertEquals("Strong bearish candle", d.checks().get(1).text()); assertTrue(d.checks().get(0).text().contains("Closed below the line"), d.checks().toString());
        assertTrue(CrossStrategy.fillChecks(d, 4985, k).stream().allMatch(Check::passed)); assertFalse(CrossStrategy.fillChecks(d, 4996, k).get(0).ok(), "filled exactly at the stop"); assertFalse(CrossStrategy.fillChecks(d, 5000, k).get(0).ok(), "filled on the wrong side of the stop");
        var far = sell(k, CROSS, new double[]{4, 71, 3, 70}); assertEquals(REFUSED, far.state()); assertTrue(far.text().contains("Too far"), far.text());
        assertTrue(sell(k, CROSS, new double[]{4, 13, 3, 9}, new double[]{9, 10, 3.5, 5.5}, new double[]{5.5, 11, 5, 8.6}).checks().get(1).text().contains("turned down again"));
    }
    @Test void aSellIsExactlyABuyInTheMirror() {
        var k = new CommodityConfig(); int n = 0;
        for (long seed = 1; seed <= 8; seed++) {
            var a = CommodityTest.days(seed, 12, 5000, 1); var s = new Series(a, 50); var u = new Series(upsideDown(a, 5000), 50);
            for (int i = 0; i < s.n; i++) {
                var b = CrossStrategy.look(s, i, 1, k, CRUDE); var d = CrossStrategy.look(CrossStrategy.CLOSE, u, i, -1, k, CRUDE); assertEquals(b.state(), d.state(), "candle " + i); assertEquals(b.crossAt(), d.crossAt());
                assertEquals(b, CrossStrategy.look(CrossStrategy.CLOSE, s, i, 1, k, CRUDE), "buying is as it was"); if (!b.ready()) continue; n++;
                assertEquals(10_000 - b.stop(), d.stop(), CRUDE.tick()); assertEquals(10_000 - b.target(), d.target(), 5 * CRUDE.tick()); assertTrue(d.target() < d.price() && d.price() < d.stop());
            }
        }
        assertTrue(n > 20, n + " signals");
    }
    @Test void theDeskSellsOnPaperToo() {
        int sold = 0, bought = 0; for (long seed = 1; seed <= 12; seed++) {
            var bars = CommodityTest.days(seed, 12, 5000, 1); var x = CommodityTest.desk(CrossStrategy.BOTH); var l = x.desk().live("CRUDE"); l.contract = new CommodityData.Contract("CRUDE", "K", "CRUDEOIL FUT", LocalDate.of(2027, 1, 19), 100, 1, null, 1);
            for (int i = 200; i < bars.size() && x.desk().state().trades.isEmpty(); i++) {
                var end = bars.get(i).time().plusSeconds(300); x.clock().now = end.plusSeconds(4); var d = end.atZone(MarketHours.IST).toLocalDate(); x.desk().hours(new MarketHours.Day(d, d.atTime(9, 0).atZone(MarketHours.IST).toInstant(), d.atTime(23, 55).atZone(MarketHours.IST).toInstant(), true, ""));
                if (l.series == null || i % 100 == 0) for (var t : List.of("gas", "oil")) x.desk().confirmReport(t);
                l.quote = CommodityTest.quote(bars.get(i).close(), x.clock().now); x.desk().take(CRUDE, l, bars.subList(Math.max(0, i - 400), i + 1), x.clock().now);
            }
            if (x.desk().state().trades.isEmpty()) continue; var t = x.desk().state().trades.get(0); if (t.side > 0) { assertTrue(t.initialStop < l.series.ema[l.last], "the stop of a buy is below the 50 EMA"); bought++; continue; } sold++;
            assertEquals(CrossStrategy.BOTH_VERSION, t.version); assertEquals(CrossStrategy.BOTH_NAME, t.strategy); assertTrue(t.entry < t.initialStop && t.entry - t.target >= 3 * t.risk - 1); assertTrue(t.why.contains("Closed below"), t.why); assertTrue(t.initialStop > l.series.ema[l.last], "the stop of a sell is above the 50 EMA");
            var now = x.clock().now.plusSeconds(10); x.desk().onQuotes(Map.of("K", CommodityTest.quote(t.target - 2, now)), now); assertFalse(t.open()); assertTrue(t.netInr > 0, "a fall is a profit for a sell"); 
        }
        assertTrue(sold > 0 && bought > 0, sold + " sold, " + bought + " bought");
    }
    @Test void theStopIsBehindTheLine() {
        var k = new CommodityConfig(); int buys = 0, sells = 0; assertEquals("commodity-v6", CrossStrategy.version(k.strategy)); assertEquals("commodity-v5", CrossStrategy.version(CrossStrategy.BOTH)); assertEquals("commodity-v4", CrossStrategy.version(CrossStrategy.CLOSE)); assertEquals("commodity-v3", CrossStrategy.version(CrossStrategy.ID));
        for (long seed = 1; seed <= 12; seed++) {
            var s = new Series(CommodityTest.days(seed, 12, 5000, 1), 50);
            for (int i = 0; i < s.n; i++) for (int side : new int[]{1, -1}) {
                var d = CrossStrategy.look(k.strategy, s, i, side, k, CRUDE); var old = CrossStrategy.look(CrossStrategy.CLOSE, s, i, side, k, CRUDE); assertEquals(old.crossAt(), d.crossAt(), "only the stop is different"); assertEquals(old.checks().stream().limit(2).toList(), d.checks().stream().limit(2).toList());
                if (d.state() != NONE) { double gap = side * (s.ema[i] - d.stop()); assertTrue(gap >= 0.15 * s.atr[i] - 1e-6 && gap <= 0.15 * s.atr[i] + CRUDE.tick() + 1e-6, "just behind the line: " + gap); }
                if (!d.ready()) continue; if (side > 0) buys++; else sells++; double risk = side * (d.price() - d.stop());
                assertTrue(risk >= 0.3 * d.atr() - 1e-6 && risk <= 3 * d.atr() + 1e-6); assertTrue(side * (d.target() - d.price()) >= 3 * risk - 1e-6, "1 to 3"); assertTrue(d.checks().get(2).text().startsWith(side > 0 ? "Just below the 50 EMA" : "Just above the 50 EMA"), d.checks().get(2).text());
            }
        }
        assertTrue(buys > 20 && sells > 20, buys + " buys, " + sells + " sells");
    }
    @Test void aSellIsDescribedAsASell() {
        assertEquals("Strong bearish candle", SellWords.of("Strong bullish candle")); assertEquals("Strong bearish candle", SellWords.of(SellWords.of("Strong bullish candle")), "may be asked twice"); assertNull(SellWords.of(null)); assertEquals("Something else", SellWords.of("Something else"));
        assertEquals("Estimated selling pressure 20% in 1 minute, 15% in 5", SellWords.of("Estimated buying pressure 20% in 1 minute, 15% in 5")); assertEquals("New sellers are coming in (open interest +0.7%)", SellWords.of("New buyers are coming in (open interest +0.7%)"));
    }
    /** Fifteen-minute candles, as set in application.yml since 29 Dec 2026. */
    @Test void theDeskAlsoWorksOnFifteenMinuteCandles() {
        int opened = 0; for (long seed = 1; seed <= 20; seed++) {
            var bars = new ArrayList<Ohlcv>(); for (var b : CommodityTest.days(seed, 30, 5000, 1)) {
                var from = Instant.ofEpochSecond(b.time().getEpochSecond() / 900 * 900); var p = bars.isEmpty() ? null : bars.get(bars.size() - 1);
                if (p == null || !p.time().equals(from)) bars.add(new Ohlcv(from, b.open(), b.high(), b.low(), b.close(), b.volume(), b.oi())); else bars.set(bars.size() - 1, new Ohlcv(from, p.open(), Math.max(p.high(), b.high()), Math.min(p.low(), b.low()), b.close(), p.volume() + b.volume(), b.oi()));
            }
            var x = CommodityTest.desk(CrossStrategy.ID, 15); var l = x.desk().live("CRUDE"); l.contract = new CommodityData.Contract("CRUDE", "K", "CRUDEOIL FUT", LocalDate.of(2027, 1, 19), 100, 1, null, 1);
            for (int i = 200; i < bars.size() && x.desk().state().trades.isEmpty(); i++) {
                var end = bars.get(i).time().plusSeconds(900); x.clock().now = end.plusSeconds(14); var d = end.atZone(MarketHours.IST).toLocalDate(); x.desk().hours(new MarketHours.Day(d, d.atTime(9, 0).atZone(MarketHours.IST).toInstant(), d.atTime(23, 55).atZone(MarketHours.IST).toInstant(), true, ""));
                if (l.series == null || i % 30 == 0) for (var t : List.of("gas", "oil")) x.desk().confirmReport(t);
                l.quote = CommodityTest.quote(bars.get(i).close(), x.clock().now); x.desk().take(CRUDE, l, bars.subList(Math.max(0, i - 400), i + 1), x.clock().now);
                assertEquals(bars.get(i).time(), l.looked, "a candle counts only after its 15 minutes");
            }
            if (x.desk().state().trades.isEmpty()) continue; opened++; var t = x.desk().state().trades.get(0); assertEquals(15, t.frame); assertEquals(1, t.side); assertEquals(0L, t.signalAt.getEpochSecond() % 900); assertTrue(t.entry > t.initialStop);
        }
        assertTrue(opened > 0, "no trade opened");
    }
    @Test void theHistoryTestComparesAllRules() {
        var k = new CommodityConfig(); k.maxRisk = 6000; k.dailyLoss = 20_000; var inv = new InventoryWatch(k, u -> ""); var rows = new ArrayList<CommodityBacktest.Row>(); int n = 0;
        for (long seed = 1; seed <= 6; seed++) for (var rule : CrossStrategy.RULES) { var r = CommodityBacktest.run(rule, CRUDE, 5, CommodityTest.days(seed, 20, 5000, 1), k, inv); assertEquals(r.signals(), r.refused() + r.stats().trades()); rows.add(r); if (rule.equals(CrossStrategy.ID)) n += r.stats().trades(); }
        assertTrue(n > 0); var t = CommodityBacktest.totals(rows, CrossStrategy.BOTH_NAME); assertEquals(5, t.size()); assertEquals(CrossStrategy.REGIME_NAME, t.get(0).rules()); assertTrue(t.get(1).inUse()); assertFalse(t.get(0).inUse() || t.get(2).inUse() || t.get(3).inUse() || t.get(4).inUse()); assertEquals(CrossStrategy.CLOSE_NAME, t.get(2).rules()); assertEquals(CrossStrategy.NAME, t.get(3).rules()); assertEquals(n, t.get(3).trades()); assertTrue(t.get(2).trades() > n, "sells come on top"); assertTrue(t.get(1).trades() > 0); assertTrue(t.get(0).trades() <= t.get(1).trades(), "the market type filter only takes trades away");
    }
}
