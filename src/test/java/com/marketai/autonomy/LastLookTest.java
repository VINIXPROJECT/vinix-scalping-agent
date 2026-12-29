package com.marketai.autonomy;

import com.marketai.ai.LocalStrategySelector;
import com.marketai.audit.Ohlcv;
import com.marketai.domain.MarketTick;
import com.marketai.flow.*;
import com.marketai.market.*;
import com.marketai.strategy.*;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.function.*;

import static org.junit.jupiter.api.Assertions.*;

/** The last step before a paper purchase, and a signal that waited for data: both are judged on what is true now. */
class LastLookTest {
    static TradePlanner.Plan plan(double entry, int quantity) { return new TradePlanner.Plan(true, "Ready", "NSE_FO|9", OrbSetup.Dir.CE, entry, entry - 10, entry + 20, quantity, 1, .5, 100, 80, 140, 20, Instant.EPOCH); }
    static final AgentRunner.Costs FINE = (p, b, a) -> null; static final FillLimits BOOK = FillLimits.DEFAULT;
    static AgentRunner.Fill look(double bid, double ask, long bidQ, long askQ, Ladder ladder, DoubleFunction<TradePlanner.Plan> again, AgentRunner.Costs costs) { return AgentRunner.price(plan(100, 75), bid, ask, bidQ, askQ, ladder == null ? ladder(bid, bidQ, ask, askQ) : ladder, null, 100, 2, .8, .05, again, costs); }
    static AgentRunner.Fill deep(Ladder l, FillLimits book) { return AgentRunner.price(plan(100, 75), l.bids().get(0).price(), l.asks().get(0).price(), 1, 1, l, book, 100, 2, .8, .05, p -> plan(p, 75), FINE); }
    static Ladder ladder(double bid, long bq, double ask, long aq) { return new Ladder(List.of(new Ladder.Level(bid, bq)), List.of(new Ladder.Level(ask, aq)), Instant.now()); }

    @Test void theWholeQuantityMustStandThere() {
        assertNull(look(99.5, 100, 500, 500, null, p -> plan(p, 75), FINE).problem()); assertTrue(look(99.5, 100, 500, 50, null, p -> plan(p, 75), FINE).problem().contains("| 50 | 75")); assertNotNull(look(99.5, 100, 50, 500, null, p -> plan(p, 75), FINE).problem(), "and it must be possible to sell it again");
        assertNotNull(look(99.5, 100, 500, 500, ladder(99.5, 500, 100, 40), p -> plan(p, 75), FINE).problem(), "the order book is newer than the quote");
    }
    @Test void thePriceIsWhatTheQuantityReallyCosts() {
        var l = new Ladder(List.of(new Ladder.Level(99, 100)), List.of(new Ladder.Level(100, 25), new Ladder.Level(0, 0), new Ladder.Level(101, 50)), Instant.now()); assertEquals((25 * 100 + 50 * 101) / 75.0, l.average(true, 75), 1e-9); assertTrue(Double.isNaN(l.average(true, 76))); assertEquals(99, l.average(false, 100), 1e-9); assertEquals(75L, l.total(true));
        var f = look(99, 100, 500, 500, l, p -> plan(p, 75), FINE); assertNull(f.problem()); assertEquals(100.7, f.plan().entry(), 1e-9, "rounded up to the next tick"); assertEquals(.7, f.slipPct(), 1e-9);
    }
    @Test void aWorsePriceOrTooSmallAWinStopsIt() {
        assertTrue(look(99, 103, 500, 500, null, p -> plan(p, 75), FINE).problem().startsWith("the gap")); assertTrue(look(102, 102.5, 500, 500, null, p -> plan(p, 75), FINE).problem().startsWith("the option price moved"));
        var thin = look(99.5, 100, 500, 500, null, p -> new TradePlanner.Plan(true, "", "NSE_FO|9", OrbSetup.Dir.CE, p, p - 20, p + 12, 75, 1, .5, 100, 80, 140, 20, Instant.EPOCH), FINE); assertTrue(thin.problem().contains("too small now")); assertTrue(thin.problem().endsWith("| 0.8"));
        assertEquals("charges", look(99.5, 100, 500, 500, null, p -> plan(p, 75), (p, b, a) -> "charges").problem()); assertEquals("One lot risks too much", look(99.5, 100, 500, 500, null, p -> new TradePlanner.Plan(false, "One lot risks too much", "", OrbSetup.Dir.CE, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, null), FINE).problem());
        assertEquals(75, look(99.5, 100, 500, 500, null, p -> plan(p, 150), FINE).plan().quantity(), "never more than the safety check saw");
    }
    // ------------------------------------------------------------------ price, quote and order book must be of one moment
    static final Instant NOW = Instant.parse("2026-12-30T06:00:00Z");
    static MarketTick quote(double bid, double ask, Instant trade, Instant got) { return new MarketTick("O", BigDecimal.valueOf(ask), BigDecimal.valueOf(bid), BigDecimal.valueOf(ask), 100, 100, 1000, 0, BigDecimal.ZERO, BigDecimal.ZERO, trade, got); }
    static Ladder book(double bid, double ask, Instant at) { return new Ladder(List.of(new Ladder.Level(bid, 100)), List.of(new Ladder.Level(ask, 100)), at); }
    static String fits(MarketTick t, Ladder l) { var p = Moment.of(t, l, NOW, 3000, 1000).problem(); return p == null ? null : p.split(" \\| ")[0]; }
    @Test void anOldOrderBookIsRefusedThoughThePriceIsFresh() {
        var fresh = quote(99, 100, NOW.minusMillis(400), NOW.minusMillis(100)); assertNull(fits(fresh, book(99, 100, NOW.minusMillis(100)))); assertEquals("STALE_DEPTH", fits(fresh, book(99, 100, NOW.minusMillis(3001)))); assertEquals("NO_DEPTH", fits(fresh, null)); assertEquals("NO_DEPTH", fits(fresh, new Ladder(List.of(), List.of(), NOW)));
        assertTrue(Moment.of(fresh, book(99, 100, NOW.minusMillis(4000)), NOW, 3000, 1000).problem().endsWith("4000 ms old | at most 3000 ms")); assertTrue(FlowScalper.temporary("STALE_DEPTH"), "the signal may ask again while it is valid");
        assertTrue(look(99.5, 100, 500, 500, new Ladder(List.of(), List.of(), NOW), p -> plan(p, 75), FINE).problem().startsWith("not enough")); assertTrue(AgentRunner.price(plan(100, 75), 99.5, 100, 500, 500, null, null, 100, 2, .8, .05, p -> plan(p, 75), FINE).problem().startsWith("NO_DEPTH"), "without an order book there is no price");
    }
    @Test void timesThatDoNotBelongTogetherAreRefused() {
        assertEquals("DEPTH_TIME_MISMATCH", fits(quote(99, 100, NOW.minusMillis(200), NOW.minusMillis(100)), book(99, 100, NOW.minusMillis(1200)))); assertEquals("DEPTH_PRICE_MISMATCH", fits(quote(99, 100, NOW.minusMillis(200), NOW.minusMillis(100)), book(99, 100.05, NOW.minusMillis(100))));
        assertEquals("TRADE_TIME_MISMATCH", fits(quote(99, 100, NOW.plusSeconds(5), NOW), book(99, 100, NOW))); assertEquals("TRADE_TIME_MISMATCH", fits(quote(99, 100, NOW.minusSeconds(11), NOW), book(99, 100, NOW))); assertEquals("NO_OPTION_PRICE", fits(quote(0, 100, NOW, NOW), book(99, 100, NOW))); assertEquals("NO_OPTION_PRICE", fits(null, book(99, 100, NOW)));
    }
    // ------------------------------------------------------------------ a delay asks the order flow again
    static final AgentRunner.Fill GOOD = new AgentRunner.Fill(plan(100, 75), null, 0, 1);
    static LongSupplier clock(long... at) { var i = new int[1]; return () -> at[Math.min(i[0]++, at.length - 1)]; }
    @Test void slowChecksAskTheOrderFlowAgain() {
        var asked = new int[2]; Supplier<FlowBoard.EntryFlow> flow = () -> { asked[0]++; return new FlowBoard.EntryFlow(null, 1.0 * asked[0], null); }; Supplier<AgentRunner.Fill> fill = () -> { asked[1]++; return GOOD; };
        var e = AgentRunner.confirmed(flow, x -> null, fill, clock(0, 1500), 1500); assertEquals(0, e.repeats()); assertTrue(GOOD == e.fill()); assertEquals(1, asked[0]);
        asked[0] = asked[1] = 0; e = AgentRunner.confirmed(flow, x -> null, fill, clock(0, 1501, 1501, 1600), 1500); assertEquals(1, e.repeats()); assertEquals(2, asked[0]); assertEquals(2, asked[1]); assertEquals(2.0, e.evidence().recentDelta(), 1e-9, "the later evidence counts");
        asked[0] = 0; e = AgentRunner.confirmed(flow, x -> x.recentDelta() > 1 ? "entry flow: gone" : null, fill, clock(0, 9000, 9000, 9100), 1500); assertEquals("entry flow: gone", e.refusal(), "confirmed before the delay, no longer after it"); assertNull(e.fill());
        e = AgentRunner.confirmed(flow, x -> null, fill, clock(0, 2000, 2000, 4000, 4000, 6000), 1500); assertTrue(e.fill().problem().startsWith("CHECKS_TOO_SLOW")); assertNull(e.evidence()); assertEquals("bad", AgentRunner.confirmed(flow, x -> null, () -> AgentRunner.Fill.no("bad"), clock(0, 1), 1500).fill().problem());
    }
    // ------------------------------------------------------------------ buying from several levels
    static Ladder three(double b2, double a2) { return new Ladder(List.of(new Ladder.Level(99.5, 40), new Ladder.Level(b2, 40)), List.of(new Ladder.Level(100, 25), new Ladder.Level(a2, 25), new Ladder.Level(100.5, 25)), NOW); }
    @Test void theWholeBookFillsAtItsAveragePrice() {
        var f = deep(three(99.3, 100.2), BOOK); assertNull(f.problem()); assertEquals(100.25, f.plan().entry(), 1e-9, "100, 100.2 and 100.5 for 25 each, up to the next tick"); assertEquals(3, f.levels()); assertEquals(75, f.plan().quantity());
        assertTrue(deep(three(99.3, 100.2), null).problem().startsWith("not enough waiting at the best price"), "the baseline stays careful"); assertTrue(deep(three(99.3, 100.2), new FillLimits(3000, 1000, 1500, 2, 1)).problem().startsWith("not enough waiting in the order book"), "all or nothing, within the levels allowed");
        assertTrue(deep(three(99.3, 104), new FillLimits(3000, 1000, 1500, 5, 1)).problem().startsWith("the whole quantity would cost too much")); assertTrue(deep(three(90, 100.2), BOOK).problem().startsWith("the whole quantity would cost too much"), "selling again counts too"); assertNotNull(deep(three(99.3, 100.2), new FillLimits(3000, 1000, 1500, 5, .1)).problem(), "the limit can be set");
        var asked = new double[2]; AgentRunner.price(plan(100, 75), 99.5, 100, 1, 1, three(99.3, 100.2), BOOK, 100, 2, .8, .05, p -> plan(p, 75), (p, b, a) -> { asked[0] = b; asked[1] = a; return null; }); assertEquals((40 * 99.5 + 35 * 99.3) / 75, asked[0], 1e-9); assertEquals(100.25, asked[1], 1e-9, "charges and gap are worked out on the averages");
    }
    @Test void aTouchedStopEndsTheSignal() {
        var t = Instant.parse("2026-12-30T06:00:10Z"); var bars = List.of(new Ohlcv(t.minusSeconds(70), 100, 101, 90, 100, 1, 0), new Ohlcv(t.plusSeconds(50), 100, 101, 95, 100, 1, 0)); assertTrue(AgentRunner.touched(bars, t, false, 95)); assertFalse(AgentRunner.touched(bars, t, false, 94), "what happened before the signal does not count"); assertTrue(AgentRunner.touched(bars, t, true, 101)); assertFalse(AgentRunner.touched(bars, t, true, 102));
    }
    static Map<String, Object> picture() {
        var d = new HashMap<String, Object>(Map.of("price", 100.0, "range1m", 2.0, "regime", "TREND_UP", "trend5m", "UP", "ema9SlopeRanges5bars", .5, "recentHigh20m", 110.0, "prevHigh", 115.0, "openingRangeHigh", 90.0)); d.put("localFacts", Map.of("dayHighBefore", 111.0)); d.put("lastCandle", Map.of("green", true, "bodyShare", .7, "closePositionInRange", .8)); return d;
    }
    @Test void aWaitingSignalIsJudgedOnThePictureOfNow() {
        String F = ScalpFamily.PULLBACK; assertNull(LocalStrategySelector.gone(picture(), false, F, 105)); var d = picture();
        d.put("regime", "SIDEWAYS"); assertTrue(LocalStrategySelector.gone(d, false, F, 105).contains("sideways")); d = picture(); d.put("trend5m", "DOWN"); assertTrue(LocalStrategySelector.gone(d, false, F, 105).contains("trend")); d = picture(); d.put("ema9SlopeRanges5bars", -.1); assertTrue(LocalStrategySelector.gone(d, false, F, 105).contains("momentum"));
        d = picture(); d.put("lastCandle", Map.of("green", false, "bodyShare", .8, "closePositionInRange", .1)); assertTrue(LocalStrategySelector.gone(d, false, F, 105).contains("candle")); d = picture(); d.put("recentHigh20m", 103.0); assertTrue(LocalStrategySelector.gone(d, false, F, 105).contains("level")); assertNotNull(LocalStrategySelector.gone(new HashMap<>(), false, F, 105)); assertNotNull(LocalStrategySelector.gone(picture(), true, F, 95), "a put in a rising market");
    }
}
