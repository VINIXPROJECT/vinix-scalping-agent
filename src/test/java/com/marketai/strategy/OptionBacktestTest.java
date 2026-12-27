package com.marketai.strategy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.audit.CostModel;
import com.marketai.audit.Ohlcv;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The test on past option prices: pricing one trade, the expiry it uses, the whole run with made-up data, and what Upstox sends. */
class OptionBacktestTest {
    static final CostModel COST = CostModel.defaults();
    static final OptionBacktest.Settings S = new OptionBacktest.Settings(0.5, 1.25, true, 2);
    static final Instant T0 = Instant.parse("2026-12-02T05:00:00Z"); // 10:30 IST
    static final LocalDate DAY = LocalDate.of(2026, 12, 2);
    static final OptionBacktest.Contract CE = new OptionBacktest.Contract("NSE_FO|1|08-12-2026", "CE", 25000, 75);

    /** An index call trade: entry 25000, stop 20 below, target 40 above, over after n minutes. */
    static SetupBacktester.Trade trade(int minutes, String why) {
        return new SetupBacktester.Trade(DAY, OrbSetup.Dir.CE, T0, 25000, 24980, 25040, 25040, why, T0.plusSeconds(60L * minutes), 2, 1.9, "Trend day");
    }
    static List<Ohlcv> bars(double... closes) { // each candle opens at the last close
        var l = new ArrayList<Ohlcv>(); double o = 100;
        for (int i = 0; i < closes.length; i++) { double c = closes[i]; l.add(new Ohlcv(T0.plusSeconds(60L * i), o, Math.max(o, c), Math.min(o, c), c, 1000, 1)); o = c; }
        return l;
    }

    @Test void theIndexCanBeRightWhileTheOptionLoses() {
        var p = OptionBacktest.price(trade(3, "Target"), CE, bars(100, 99, 98, 99), S, COST); // index target hit, but time decay ate it
        assertEquals("Index: Target", p.why());
        assertEquals(100.5, p.entry(), 1e-9); assertEquals(98.5, p.exit(), 1e-9);
        assertEquals(-150 - COST.roundTrip(100.5, 98.5, 75), p.netInr(), 1e-9);
    }

    @Test void theOptionsOwnStopAndTargetCountFirst() {
        var stop = OptionBacktest.price(trade(5, "Target"), CE, bars(95, 87, 110, 130, 130, 130), S, COST); // stop = 100.5 - 0.5 x 20 x 1.25 = 88
        assertEquals("Option stop", stop.why()); assertEquals(87.5, stop.exit(), 1e-9);
        var target = OptionBacktest.price(trade(5, "Stop"), CE, bars(105, 121, 90, 90, 90, 90), S, COST); // target = 100.5 + 20 = 120.5
        assertEquals("Option target", target.why()); assertTrue(target.netInr() > 0);
    }

    @Test void aTradeWithoutPricesIsLeftOut() {
        assertNull(OptionBacktest.price(trade(3, "Target"), CE, List.of(), S, COST));
        assertNull(OptionBacktest.price(trade(10, "Target"), CE, bars(100, 101), S, COST), "no price near the exit");
        var late = bars(100, 101).stream().map(b -> new Ohlcv(b.time().plusSeconds(600), b.open(), b.high(), b.low(), b.close(), 1, 1)).toList();
        assertNull(OptionBacktest.price(trade(20, "Target"), CE, late, S, COST), "first traded ten minutes after the entry");
    }

    @Test void itUsesTheExpiryLiveTradingWouldUse() {
        var past = List.of(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 3), LocalDate.of(2026, 12, 8));
        assertEquals(LocalDate.of(2026, 12, 8), OptionBacktest.expiryFor(past, DAY, S), "tomorrow's is too close");
        assertNull(OptionBacktest.expiryFor(past, LocalDate.of(2026, 12, 7), S), "the right one has not expired yet: no past prices");
    }

    @Test void theWholeRunPicksTheNearestStrikeAndAsksForEachDayOnce() throws Exception {
        int[] asked = {0};
        var src = new OptionBacktest.Source() {
            public List<LocalDate> expiries(String u) { return List.of(LocalDate.of(2026, 12, 8)); }
            public List<OptionBacktest.Contract> contracts(String u, LocalDate e) { return List.of(new OptionBacktest.Contract("far", "CE", 25200, 75), new OptionBacktest.Contract("put", "PE", 25000, 75), CE); }
            public List<Ohlcv> minutes(String c, LocalDate d) { assertEquals(CE.key(), c); asked[0]++; return bars(105, 121, 121, 121); }
        };
        var trades = new ArrayList<SetupBacktester.Trade>(); for (int i = 0; i < 25; i++) trades.add(trade(3, "Target"));
        var ps = OptionBacktest.run("NSE_INDEX|Nifty 50", trades, src, S, COST, x -> { });
        assertEquals(25, ps.size()); assertEquals(1, asked[0]);
        var r = OptionBacktest.summarize("k", "NIFTY", "r", "rule", trades, ps);
        assertEquals(25, r.wins()); assertTrue(r.netInr() > 0); assertNull(r.profitFactor(), "no loss yet: cannot be worked out");
    }

    @Test void upstoxAnswersAreRead() throws Exception {
        var m = new ObjectMapper();
        assertEquals(List.of(LocalDate.of(2026, 11, 24), LocalDate.of(2026, 12, 1)), OptionBacktest.parseExpiries(m.readTree("{\"status\":\"success\",\"data\":[\"2026-12-01\",\"2026-11-24\"]}")));
        var c = OptionBacktest.parseContracts(m.readTree("{\"status\":\"success\",\"data\":[{\"instrument_key\":\"NSE_FO|54452|24-04-2025\",\"instrument_type\":\"CE\",\"strike_price\":20400,\"lot_size\":75}]}"));
        assertEquals("NSE_FO|54452|24-04-2025", c.get(0).key()); assertEquals(75, c.get(0).lot()); assertEquals(20400, c.get(0).strike(), 1e-9);
    }

    @Test void optionBrokerageIsAFlatTwentyRupeesAnOrder() {
        assertTrue(COST.roundTrip(100, 100, 75) > 47.2, "two orders at 20 plus 18% GST, before the other charges");
        assertEquals(COST.roundTrip(10, 10, 75) > 47.2, true, "a cheap option pays the same brokerage");
    }
}
