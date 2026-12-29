package com.marketai.flow;

import com.marketai.audit.*;
import com.marketai.controller.NseOptionsController;
import com.marketai.domain.MarketTick;
import com.marketai.market.*;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Order flow: who was in a hurry, the five signs, the zones, and the record of the stock ideas. */
class FlowTest {
    static final LocalDate DAY = LocalDate.of(2026, 12, 28);
    static Instant at(int h, int m, int s) { return DAY.atTime(h, m, s).atZone(Candles.IST).toInstant(); }
    static MarketTick tick(String key, double p, double bid, double ask, long vol, Instant t) { return new MarketTick(key, BigDecimal.valueOf(p), BigDecimal.valueOf(bid), BigDecimal.valueOf(ask), 1, 1, vol, 0, BigDecimal.ZERO, BigDecimal.ZERO, t, t); }
    static Ohlcv bar(int i, double o, double h, double l, double c) { return new Ohlcv(at(9, 15, 0).plusSeconds(180L * i), o, h, l, c, 1000, 0); }

    @Test void volumeGoesToTheSideThatWasInAHurry() {
        var f = new FlowTracker(null); String k = "NSE_EQ|X";
        f.onTick(tick(k, 100, 99.9, 100.1, 1000, at(10, 0, 0)));  // the first update only sets the start
        f.onTick(tick(k, 100.1, 100, 100.2, 1300, at(10, 0, 5))); // paid the ask that stood before: 300 bought
        f.onTick(tick(k, 100, 99.9, 100.1, 1400, at(10, 0, 9)));  // hit the bid: 100 sold
        f.onTick(tick(k, 100, 99.9, 100.1, 1350, at(10, 0, 10))); // late update: ignored
        var s = f.stats(k, at(10, 0, 11));
        assertEquals(300, s.buy(), 1e-9); assertEquals(100, s.sell(), 1e-9); assertEquals(75, s.buyPct(), 1e-9); assertFalse(s.usable(), "two updates are too few to say something");
        f.onTick(tick(k, 100, 99.9, 100.1, 9000, at(10, 5, 0))); assertEquals(7600, f.stats(k, at(10, 5, 1)).missed(), 1e-9, "nobody knows what happened during a gap"); assertEquals(400, f.stats(k, at(10, 5, 1)).observed(), 1e-9);
        assertNull(f.stats(k, at(10, 5, 1).plusSeconds(86400)), "yesterday never counts today");
        f.onTick(tick("NSE_INDEX|Nifty 50", 25000, 0, 0, 5, at(10, 0, 0))); assertNull(f.stats("NSE_INDEX|Nifty 50", at(10, 0, 1)));
    }

    @Test void aBrokenListenerNeverStopsPrices() {
        var ticks = new MarketTickService(new CandleAggregator()); ticks.listen(t -> { throw new IllegalStateException(); });
        ticks.onTick(tick("K", 5, 4, 6, 1, at(10, 0, 0))); assertEquals(5, ticks.latest("K").ltp().doubleValue(), 1e-9);
    }

    @Test void signsTooCloseToCallCountForNobody() {
        var up = FlowSigns.read(new FlowSigns.Input(101, 100.0, 100.0, 60.0, 500.0, 10000, 20.0)); assertEquals(1, up.side()); assertEquals(5, up.agree());
        var flat = FlowSigns.read(new FlowSigns.Input(100.01, 100.0, 100.0, 50.5, 5.0, 10000, 1.0)); assertEquals(0, flat.side()); assertEquals(5, flat.n());
        var part = FlowSigns.read(new FlowSigns.Input(99, 100.0, null, null, null, 0, null)); assertEquals(1, part.n(), "missing data is left out"); assertEquals(-1, part.side());
        assertEquals(100, FlowSigns.strength(up, 60.0, 5.0, 20.0, 1.0, 10, 5, 20, 1)); assertEquals(0, FlowSigns.strength(flat, 50.5, 0.0, 1.0, 0.01, 10, 5, 20, 1));
    }

    /** Quiet candles, one red candle, then a sharp rise: the red candle becomes a buy zone. */
    static List<Ohlcv> rise() {
        var b = new ArrayList<Ohlcv>(); for (int i = 0; i < 10; i++) b.add(bar(i, 100, 100.5, 99.5, i % 2 == 0 ? 100.1 : 100));
        b.add(bar(10, 100.2, 100.3, 99.5, 99.7)); b.add(bar(11, 99.7, 102.2, 99.7, 102)); b.add(bar(12, 102, 103, 101.8, 102.8)); return b;
    }

    @Test void aZoneIsTheLastCandleBeforeTheBreakOut() {
        var b = rise(); assertTrue(Zones.find(b.subList(0, 11), 99.7, null, 630).isEmpty(), "not known before the break-out happened");
        var z = Zones.find(b, 102.8, 101.0, 630); var buy = Zones.nearest(z, true, 102.8, 10);
        assertEquals(99.5, buy.low(), 1e-9); assertEquals(100.3, buy.high(), 1e-9); assertFalse(buy.touched()); assertEquals(2.5, buy.distance(102.8), 1e-9);
        assertNull(Zones.nearest(z, true, 102.8, 1), "too far away");
        b.add(bar(13, 102.8, 102.9, 100.1, 100.4)); assertTrue(Zones.nearest(Zones.find(b, 100.4, 101.0, 630), true, 100.4, 1).touched());
        b.add(bar(14, 100.4, 100.5, 98.9, 99)); assertNull(Zones.nearest(Zones.find(b, 99, 101.0, 630), true, 99, 10), "a close beyond it ends the zone");
    }

    static FlowBoard.Row row(String sym, double price, int side, int strength, List<Zones.Zone> z, double atr) {
        var signs = List.of(new FlowSigns.Sign("a", side), new FlowSigns.Sign("b", side), new FlowSigns.Sign("c", side), new FlowSigns.Sign("d", side));
        return new FlowBoard.Row("NSE_EQ|" + sym, sym, false, price, 1, 0.5, 60.0, 10.0, new FlowSigns.Flow(side, side > 0 ? 4 : 0, side < 0 ? 4 : 0, signs), strength, 1, null, null, null, z, atr);
    }
    static Zones.Zone zone(boolean buy, double lo, double hi, int q) { return new Zones.Zone(buy, lo, hi, 5, 3, false, 1, q, List.of()); }

    @Test void anIdeaNeedsFlowAndAZoneOnTheSameSide() {
        var z = List.of(zone(true, 995, 999, 90));
        var i = FlowBoard.idea(row("X", 1000, 1, 80, z, 4), 660, at(11, 0, 0)); assertNotNull(i); assertEquals(993, i.stop(), 1e-9); assertEquals(1010.5, i.target(), 1e-9);
        assertNull(FlowBoard.idea(row("X", 1000, -1, 80, z, 4), 660, at(11, 0, 0)), "sellers in control at a buy zone is no idea");
        assertNull(FlowBoard.idea(row("X", 1000, 1, 80, List.of(zone(true, 995, 999, 50)), 4), 660, at(11, 0, 0)), "poor zone");
        assertNull(FlowBoard.idea(row("X", 1000, 1, 80, z, 4), 880, at(14, 40, 0)), "too late in the day");
    }

    @Test void ideasAreScoredAfterCostsAndNeverGuessed() {
        var x = new FlowRecord.Item(); x.buy = true; x.entry = 1000; x.stop = 990; x.target = 1015;
        assertFalse(FlowRecord.step(x, 1005, at(11, 0, 0))); assertTrue(FlowRecord.step(x, 1016, at(11, 1, 0))); assertEquals("TARGET", x.outcome); assertEquals(1.45, x.netPct, 1e-9); assertEquals(1.45, x.netR, 1e-9);
        var y = new FlowRecord.Item(); y.buy = true; y.entry = 1000; y.stop = 990; y.target = 1015; FlowRecord.step(y, 985, at(11, 0, 0)); assertEquals(-1.55, y.netPct, 1e-9, "a jump past the stop costs the full jump");
        var rec = new FlowRecord(new com.marketai.phase4.NoJournal(), new MarketTickService(new CandleAggregator()));
        var idea = new FlowBoard.Idea("NSE_EQ|X", "X", true, 1000, 995, 999, 993, 1010, 4, 5, 80, 90, "", at(11, 0, 0));
        rec.add(List.of(idea), at(11, 0, 0)); rec.add(List.of(idea), at(11, 1, 0)); assertEquals(1L, rec.summary().get("open"), "one open idea per stock");
        rec.follow(at(9, 0, 0).plusSeconds(86400)); assertEquals(0, rec.summary().get("finished"), "without a price at the close there is no result");
    }

    @Test void thePictureOfTheDayKeepsGapsAndStartsFreshEachDay() {
        var d = new DayPaths(new com.marketai.phase4.NoJournal()); d.add(Map.of("X", 1.0), at(9, 16, 0)); d.add(Map.of("X", 1.234), at(9, 25, 0)); d.add(Map.of("X", 9.0), at(15, 31, 0));
        assertEquals(Map.of("X", Arrays.asList(1.0, null, null, 1.23)), d.view().get("paths")); d.add(Map.of("Y", 2.0), at(9, 16, 0).plusSeconds(86400)); assertEquals(Map.of("Y", List.of(2.0)), d.view().get("paths"));
    }

    @Test void theBoardReadsAnIndexFromItsFuture() {
        String nifty = "NSE_INDEX|Nifty 50", fut = "NSE_FO|1"; var now = Instant.now(); var today = Candles.day(now); // the live feed carries today's date
        if (!Candles.day(now.minusSeconds(60)).equals(today)) return; // the first minute after midnight
        var ticks = new MarketTickService(new CandleAggregator()); var tracker = new FlowTracker(ticks);
        var nse = new NseOptionsController(null, null, null) {
            @Override public synchronized List<Contract> catalog() { return List.of(new Contract("o1", nifty, "NIFTY", "CE", "2026-12-29", 25000, 75, BigDecimal.ONE), new Contract("o2", "NSE_EQ|A", "HDFCBANK", "CE", "2026-12-29", 100, 1, BigDecimal.ONE),
                    new Contract("o3", "NSE_EQ|B", "RELIANCE", "CE", "2026-12-29", 100, 1, BigDecimal.ONE), new Contract("o4", "NSE_EQ|C", "ICICIBANK", "CE", "2026-12-29", 100, 1, BigDecimal.ONE)); }
            @Override public Map<String, String> futures() { return Map.of(nifty, fut); }
        };
        var asked = new ArrayList<String>();
        var data = new AuditData(null, null) { @Override public Pack get(String k, boolean d, int a) { asked.add(k); return null; } @Override public Pack peek(String k) { return null; } };
        for (int i = 0; i <= 30; i++) for (String k : List.of(fut, "NSE_EQ|A", "NSE_EQ|B", "NSE_EQ|C")) { double p = k.equals(fut) ? 25100 + i : 100 + i * 0.1; ticks.onTick(tick(k, p, p - 0.05, p, 1000 + i * 100, now.minusSeconds(31 - i))); }
        ticks.onTick(tick(nifty, 25080, 0, 0, 0, now)); ticks.onBook(fut, 25000, 3000, 1000, 24900); for (String k : List.of("A", "B", "C")) ticks.onBook("NSE_EQ|" + k, 100, 3000, 1000, 99);
        var board = new FlowBoard(nse, ticks, tracker, data, null, null, nifty, "HDFCBANK,RELIANCE,ICICIBANK", "");
        var snap = board.look(now); assertEquals(1, snap.indices().size()); assertEquals(3, snap.stocks()); assertEquals(3, snap.up());
        var r = snap.indices().get(0); assertEquals(1, r.flow().side()); assertEquals(1.0, r.heavyUp(), 1e-9); assertEquals(25080, r.price(), 1e-9, "the price is the index, the flow its future");
        var call = board.scalpFacts(nifty, false, 25080, 10, "none", now); var put = board.scalpFacts(nifty, true, 25080, 10, "none", now);
        assertEquals(1.0, call.get("flowAgree"), 1e-9); assertEquals(0.0, put.get("flowAgree"), 1e-9); assertEquals(1.0, call.get("heavyAgree"), 1e-9); assertEquals(-1.0, put.get("heavyAgree"), 1e-9); assertEquals(50, call.get("futBuyEdge"), 1e-9);
        assertTrue(board.sentence(nifty, true, now).startsWith("Order flow: 4 of 4 signs agree")); assertTrue(board.sentence(nifty, false, now).contains("more point the other way"));
        assertEquals("", board.sentence(nifty, true, now.plusSeconds(100)), "an old picture is not shown"); assertTrue(board.scalpFacts(nifty, false, 25080, 10, "none", now.plusSeconds(100)).isEmpty());
        assertEquals(3, board.stocks().size()); assertNull(board.open("NOPE", now)); assertEquals("RELIANCE", board.open("reliance", now).symbol()); assertTrue(asked.contains("NSE_EQ|B"));
        assertEquals(3, snap.buyers().size()); assertTrue(snap.ideas().isEmpty(), "no candles, no zone, no idea");
        asked.remove(asked.size() - 1); // the click above
        assertTrue(asked.stream().filter(k -> k.contains("_EQ|")).count() <= 2, "shares may ask for only two candle sets at a time");
    }
}
