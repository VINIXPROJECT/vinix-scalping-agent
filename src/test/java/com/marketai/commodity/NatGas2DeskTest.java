package com.marketai.commodity;

import com.marketai.audit.Ohlcv;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class NatGas2DeskTest {
    static final class Fake implements NatGas2Desk.Source {
        List<Ohlcv> past = new ArrayList<>(), today = new ArrayList<>(); double last, bid, ask; Instant seen; CommodityData.Contract c = new CommodityData.Contract("NATGAS", "MCX_FO|1", "NATURALGASMINI JAN FUT", LocalDate.of(2027, 1, 27), 1, 1, null);
        public CommodityData.Contract contract() { return c; }
        public List<Ohlcv> candles(String key, LocalDate from, LocalDate to) { return new ArrayList<>(past); }
        public List<Ohlcv> today(String key) { return new ArrayList<>(today); }
        public CommodityBroker.Quote quote(String key, Instant now) { return new CommodityBroker.Quote(last, bid, ask, 100, 0, now.minusSeconds(1), now); }
        public MarketHours.Day hours(LocalDate d) { return new MarketHours.Day(d, Instant.parse("2000-01-01T00:00:00Z"), Instant.parse("2100-01-01T00:00:00Z"), true, "test"); }
        void price(double p) { last = p; bid = p - 0.1; ask = p + 0.1; }
    }
    static final class Clk extends Clock { Instant now; Clk(Instant n) { now = n; } public ZoneId getZone() { return ZoneOffset.UTC; } public Clock withZone(ZoneId z) { return this; } public Instant instant() { return now; } }

    static Instant end(List<Ohlcv> l) { return l.get(l.size() - 1).time().plusSeconds(7200); }

    @Test void buysAfterTheCloseAndSellsAtTheUpperBand() throws Exception {
        var f = new Fake(); var x = BandTrendTest.lines(); double lo = x.lower[x.n - 1]; f.past.addAll(BandTrendTest.bars(new double[]{lo + 1, lo + 2, lo - 2, lo + 1.5})); f.price(lo + 1.6);
        var clock = new Clk(end(f.past).plusSeconds(60)); var d = new NatGas2Desk(f, new CommodityConfig(), null, null, null, clock); d.step(clock.now);
        var t = d.openTrade(); assertNotNull(t, "bought one lot"); assertEquals("BUY", t.side); assertEquals(BandTrend.BAND, t.why); assertEquals(lo + 1.7, t.entry, 1e-9); assertFalse(t.armed);
        d.step(clock.now.plusSeconds(10)); assertEquals(1, d.state().trades.size(), "one position at a time");
        var y = d.lines(); double up = y.upper[y.n - 1]; var next = new Ohlcv(end(f.past), lo + 1.5, up + 3, lo + 1, up + 1, 100, 0); f.today.add(next);
        clock.now = next.time().plusSeconds(60); f.price(up + 1); d.step(clock.now); assertTrue(d.openTrade() == null, "the still running candle is not used, but the live price touched the band");
        assertEquals("Touched the upper band", t.reason); assertTrue(t.netInr > 0); assertTrue(t.costsInr > 0); assertEquals(t.grossInr - t.costsInr, t.netInr, 1e-9);
        assertNotNull(d.view().get("past")); assertEquals(1, ((Map<?, ?>) d.view().get("total")).get("trades"));
    }
    @Test void noTradeWhenSwitchedOffOrLate() throws Exception {
        var f = new Fake(); var x = BandTrendTest.lines(); double lo = x.lower[x.n - 1]; f.past.addAll(BandTrendTest.bars(new double[]{lo + 1, lo + 2, lo - 2, lo + 1.5})); f.price(lo + 1.6);
        var clock = new Clk(end(f.past).plusSeconds(60)); var off = new NatGas2Desk(f, new CommodityConfig(), null, null, null, clock); off.on(false); off.step(clock.now); assertNull(off.openTrade());
        var late = new NatGas2Desk(f, new CommodityConfig(), null, null, null, clock); late.step(end(f.past).plusSeconds(60L * 40)); assertNull(late.openTrade());
        assertTrue(late.state().missed.get(0).reason.contains("minutes ago"));
    }
    @Test void aCandleThatIsStillRunningIsNotUsed() throws Exception {
        var f = new Fake(); var x = BandTrendTest.lines(); double lo = x.lower[x.n - 1]; f.past.addAll(BandTrendTest.bars(new double[]{lo + 1, lo + 2, lo - 2, lo + 1.5})); f.price(lo + 1.6);
        var clock = new Clk(end(f.past).minusSeconds(600)); var d = new NatGas2Desk(f, new CommodityConfig(), null, null, null, clock); d.step(clock.now);
        assertNull(d.openTrade(), "the signal candle has not closed yet"); assertEquals(f.past.size() - 1, d.lines().n);
    }
    @Test void theNormalNaturalGasMiniIsUntouched() {
        assertEquals("Natural Gas Mini", CommoditySpec.of("NATGAS").name()); assertEquals(4, CommoditySpec.ALL.size(), "Mini-2 is not one of the desk's commodities");
        assertEquals(CrossStrategy.REGIME, new CommodityConfig().strategy);
    }
}
