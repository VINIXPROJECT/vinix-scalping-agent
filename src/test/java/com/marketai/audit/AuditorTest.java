package com.marketai.audit;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.*;

class AuditorTest {
    static final LocalDate TODAY = LocalDate.of(2026, 12, 17); // Thursday
    static final Instant NOW = ZonedDateTime.of(2026, 12, 17, 11, 0, 0, 0, Candles.IST).toInstant();

    /** Minute candles for one session from 09:15 up to (not including) endMinute. */
    static List<Ohlcv> session(LocalDate d, int endMinute, double startPrice, double step, double volume, double half) {
        var out = new ArrayList<Ohlcv>();
        for (int m = Candles.OPEN_MIN, i = 0; m < endMinute; m++, i++) {
            double c = startPrice + i * step;
            Instant t = d.atTime(m / 60, m % 60).atZone(Candles.IST).toInstant();
            out.add(new Ohlcv(t, c - step / 2, c + half, c - half, c, volume, 0));
        }
        return out;
    }

    /** Two up-steps then one down-step: RSI stays inside the 55-75 band the live rule requires. */
    static List<Ohlcv> noisyUptrend(LocalDate d) {
        var out = new ArrayList<Ohlcv>();
        double c = 100;
        for (int m = Candles.OPEN_MIN, i = 0; m < Candles.CLOSE_MIN; m++, i++) {
            double open = c;
            c += (i % 3 == 2) ? -0.2 : 0.2;
            Instant t = d.atTime(m / 60, m % 60).atZone(Candles.IST).toInstant();
            out.add(new Ohlcv(t, open, Math.max(open, c) + 0.05, Math.min(open, c) - 0.05, c, 500, 0));
        }
        return out;
    }

    static List<Ohlcv> underlying() {
        var all = new ArrayList<Ohlcv>();
        double price = 25900;
        for (LocalDate d : List.of(LocalDate.of(2026, 12, 14), LocalDate.of(2026, 12, 15), LocalDate.of(2026, 12, 16))) {
            var s = session(d, Candles.CLOSE_MIN, price, 2, 0, 1);
            all.addAll(s);
            price = s.get(s.size() - 1).close();
        }
        all.addAll(session(TODAY, 11 * 60, price, 2, 0, 1));
        return all;
    }

    static List<Ohlcv> daily() {
        var out = new ArrayList<Ohlcv>();
        for (int i = 0; i < 30; i++) {
            double c = 25000 + i * 30;
            out.add(new Ohlcv(TODAY.minusDays(30 - i).atStartOfDay(Candles.IST).toInstant(), c - 10, c + 50, c - 50, c, 0, 0));
        }
        return out;
    }

    static AuditInputs good() {
        double entry = 110.1, stop = Math.round(entry * 95) / 100.0, target = Math.round(entry * 110) / 100.0;
        return new AuditInputs("NSE_FO|1", "NIFTY 26000 CE", "NSE_INDEX|Nifty 50", "NIFTY", true,
                "CE", TODAY.plusDays(7), 75,
                true, 109.9, 110.1, 110.0, 5000, 5000, 0.5,
                75, entry, stop, target, NOW,
                session(TODAY, 11 * 60, 100, 0.1, 1000, 0.1), underlying(), daily(),
                session(TODAY, 11 * 60, 14.2, 0, 0, 0), List.of(new Ohlcv(TODAY.minusDays(1).atStartOfDay(Candles.IST).toInstant(), 14, 14, 14, 14, 0, 0)),
                Set.of(), List.of(), null, false, null, 0, 0, -1, 100000.0, false);
    }

    /** Copy of good() with a few fields replaced, via a mutable builder-ish lambda. */
    static AuditInputs change(UnaryOperator<Object[]> f) {
        var a = good();
        Object[] v = {a.instrumentKey(), a.symbol(), a.underlyingKey(), a.underlyingSymbol(), a.index(), a.optionType(), a.expiry(), a.lotSize(),
                a.tickFresh(), a.bid(), a.ask(), a.ltp(), a.bidQty(), a.askQty(), a.delta(), a.quantity(), a.entry(), a.stop(), a.target(), a.now(),
                a.optionMinutes(), a.underlyingMinutes(), a.underlyingDaily(), a.vixMinutes(), a.vixDaily(), a.banned(), a.events(), a.fundamentals(), a.fundamentalsLoaded(), a.setupEvidence(), a.underlyingStop(), a.underlyingTarget(), a.timeStopMinute(), a.brokerFunds(), a.adviceOnly()};
        v = f.apply(v);
        @SuppressWarnings("unchecked") var r = new AuditInputs((String) v[0], (String) v[1], (String) v[2], (String) v[3], (Boolean) v[4], (String) v[5], (LocalDate) v[6], (Integer) v[7],
                (Boolean) v[8], (Double) v[9], (Double) v[10], (Double) v[11], (Long) v[12], (Long) v[13], (Double) v[14], (Integer) v[15], (Double) v[16], (Double) v[17], (Double) v[18], (Instant) v[19],
                (List<Ohlcv>) v[20], (List<Ohlcv>) v[21], (List<Ohlcv>) v[22], (List<Ohlcv>) v[23], (List<Ohlcv>) v[24], (Set<String>) v[25], (List<Event>) v[26], (Fundamentals) v[27], (Boolean) v[28], (Check) v[29], (Double) v[30], (Double) v[31], (Integer) v[32], (Double) v[33], (Boolean) v[34]);
        return r;
    }

    static AuditReport run(AuditInputs in) { return new Auditor(AuditConfig.defaults()).audit(in); }

    static boolean blocked(AuditReport r, String name) {
        return r.blockers().stream().anyMatch(c -> c.name().equals(name));
    }

    @Test void costModelIsRealistic() {
        double c = CostModel.defaults().roundTrip(100, 110, 75);
        assertTrue(c > 62 && c < 70, "round-trip cost was " + c); // 2 x INR 20 brokerage, 12.4 STT, about 5.7 exchange, 18% GST
    }

    @Test void aggregatesFiveMinuteCandlesAndDropsIncompleteOnes() {
        var m = session(TODAY, Candles.OPEN_MIN + 12, 100, 1, 10, 0.5); // 2 full buckets + 2 minutes
        var asOf = m.get(11).time().plusSeconds(60);
        var five = Candles.aggregate(m, 5, asOf);
        assertEquals(2, five.size());
        assertEquals(m.get(0).open(), five.get(0).open(), 1e-9);
        assertEquals(m.get(4).close(), five.get(0).close(), 1e-9);
        assertEquals(50.0, five.get(0).volume(), 1e-9);
    }

    @Test void rejectsUnclosedFiveMinuteCandles() {
        var m = session(TODAY, Candles.OPEN_MIN + 5, 100, 1, 10, 0.5);
        var asOf = m.get(4).time().plusSeconds(30);
        assertTrue(Candles.aggregate(m, 5, asOf).isEmpty());
        assertEquals(1, Candles.aggregate(m, 5, asOf.plusSeconds(30)).size());
    }

    @Test void rejectsFiveMinuteCandlesWithMissingMinutes() {
        var m = new ArrayList<>(session(TODAY, Candles.OPEN_MIN + 5, 100, 1, 10, 0.5));
        m.remove(2);
        var asOf = m.get(m.size() - 1).time().plusSeconds(60);
        assertTrue(Candles.aggregate(m, 5, asOf).isEmpty());
    }

    @Test void parsesEventsBanListAndFundamentals() {
        var ev = EventCalendar.parse(List.of("date,scope,type,severity,note", "2026-12-17,RELIANCE,RESULTS,,Q2", "# x", "2026-12-18,INDEX,RBI_POLICY,BLOCK,policy"));
        assertEquals(2, ev.size());
        assertEquals(Status.BLOCK, ev.get(0).severity());
        assertEquals(1, EventCalendar.applicable(ev, "RELIANCE", false, TODAY, 0).size());
        assertEquals(1, EventCalendar.applicable(ev, "SENSEX", true, TODAY, 2).size());
        assertTrue(BanList.parse("Securities in Ban For Date 17-DEC-2026\n1,RELIANCE\n2,ZEEL\n").contains("ZEEL"), "ban parse");
        var fu = Fundamentals.parse(List.of("symbol,asOf", "TCS,2026-11-01,-5,10,-60,QUALIFIED,NONE,30,note"));
        assertEquals("QUALIFIED", fu.get("TCS").auditorOpinion());
        assertEquals(30.0, fu.get("TCS").pledgePct(), 1e-9);
    }

    @Test void backtesterFindsNoTradesInFlatMarketAndTradesInTrend() {
        var flat = session(TODAY, Candles.CLOSE_MIN, 100, 0, 500, 0.01);
        assertEquals(0, Backtester.run(flat, 75, CostModel.defaults(), 5, 5, 10).trades());
        var trend = new ArrayList<Ohlcv>();
        for (int d = 0; d < 3; d++) trend.addAll(noisyUptrend(TODAY.minusDays(3 - d)));
        var r = Backtester.run(trend, 75, CostModel.defaults(), 5, 5, 10);
        assertTrue(r.trades() > 0 && r.sessions() == 3, "trend should produce trades: " + r.text());
    }

    @Test void healthySetupIsApprovedWithExactPlan() {
        var r = run(good());
        assertTrue(r.approved(), "expected approval but got:\n" + r.toText());
        assertTrue(r.plan().contains("LIMIT 110.10") && r.plan().contains("STOP-LOSS 104.60") && r.plan().contains("TARGET 121.11")
                && r.plan().contains("time stop 11:30") && r.plan().contains("5-min EMA20"), r.plan());
    }

    @Test void staleTickBlocks() {
        var r = run(change(v -> { v[8] = false; return v; }));
        assertTrue(blocked(r, "live-tick"), r.toText());
        assertTrue(r.plan().isEmpty(), "blocked report must not carry a plan");
    }

    @Test void putAgainstBullishUnderlyingBlocks() {
        assertTrue(blocked(run(change(v -> { v[5] = "PE"; return v; })), "underlying-5m"));
    }

    @Test void bannedStockWithAuditorFlagAndResultsTodayBlocks() {
        var r = run(change(v -> {
            v[1] = "RELIANCE 1300 CE"; v[2] = "NSE_EQ|INE002A01018"; v[3] = "RELIANCE"; v[4] = false;
            v[25] = Set.of("RELIANCE");
            v[26] = EventCalendar.parse(List.of("2026-12-17,RELIANCE,RESULTS,,quarterly"));
            v[27] = Fundamentals.parse(List.of("RELIANCE,2026-11-01,100,90,10,QUALIFIED,NONE,60,x")).get("RELIANCE");
            v[28] = true;
            return v;
        }));
        assertTrue(blocked(r, "fno-ban"), r.toText());
        assertTrue(blocked(r, "fundamentals"), r.toText());
        assertTrue(blocked(r, "calendar"), r.toText());
    }

    @Test void cheapPremiumIsBlockedBecauseCostsEatTheMove() {
        var r = run(change(v -> { v[9] = 5.9; v[10] = 6.1; v[11] = 6.0; v[16] = 6.1; v[17] = 5.8; v[18] = 6.71; return v; }));
        assertTrue(blocked(r, "costs"), r.toText());
    }

    @Test void thinProfitStopsARealOrderButHasItsOwnName() {
        int thin = 0, full = 0, fine = 0;
        for (double target = 7; target < 30; target += .25) { double tg = target; var r = run(change(v -> { double e = ((Number) v[16]).doubleValue(); v[17] = e - 6; v[18] = e + tg; return v; }));
            if (blocked(r, Auditor.THIN)) { thin++; assertFalse(r.approved(), "no real order"); assertFalse(blocked(r, "costs")); } else if (blocked(r, "costs")) full++; else fine++; }
        assertTrue(thin > 0 && fine > 0, thin + " thin, " + full + " refused, " + fine + " fine");
    }

    @Test void vixSpikeBlocks() {
        assertTrue(blocked(run(change(v -> { v[23] = session(TODAY, 11 * 60, 17, 0, 0, 0); return v; })), "india-vix"));
    }

    @Test void lateEntryBlocks() {
        var late = ZonedDateTime.of(2026, 12, 17, 15, 16, 0, 0, Candles.IST).toInstant();
        assertTrue(blocked(run(change(v -> { v[19] = late; return v; })), "session"));
    }

    @Test void strategyPlanUsesUnderlyingLevelsAndHistoryEvidence() {
        var r = run(change(v -> { v[29] = Check.block("HISTORY", "setup-backtest", "Loses 0.40R per trade after costs"); v[30] = 26080.0; v[31] = 26200.0; v[32] = 11 * 60 + 45; return v; }));
        assertTrue(blocked(r, "setup-backtest"), r.toText());
        var ok = run(change(v -> { v[29] = Check.pass("HISTORY", "setup-backtest", "Positive"); v[30] = 26080.0; v[31] = 26200.0; v[32] = 11 * 60 + 45; return v; }));
        assertTrue(ok.approved(), ok.toText());
        assertTrue(ok.plan().contains("falls to 26080.00") && ok.plan().contains("reaches 26200.00") && ok.plan().contains("time stop 11:45"), ok.plan());
    }

    @Test void notEnoughMoneyInUpstoxBlocks() {
        var r = run(change(v -> { v[33] = 100.0; return v; }));
        assertTrue(blocked(r, "broker-funds"), r.toText());
        assertTrue(r.toText().contains("Upstox has INR 100 available"), r.toText());
        var unknown = run(change(v -> { v[33] = Double.NaN; return v; }));
        assertTrue(unknown.approved(), "unknown funds only warn: " + unknown.toText());
    }

    @Test void brokenInputFailsClosed() {
        var r = run(change(v -> { v[21] = null; v[22] = null; v[20] = null; return v; }));
        assertFalse(r.approved(), r.toText());
    }

    /** Buying shares (scalp mode): no expiry, plan in shares, intraday share charges. */
    @Test void sharesAreAuditedAsIntradayShares() {
        var stock = new ArrayList<Ohlcv>();
        double px = 480;
        for (LocalDate d : List.of(LocalDate.of(2026, 12, 14), LocalDate.of(2026, 12, 15), LocalDate.of(2026, 12, 16))) {
            var s = session(d, Candles.CLOSE_MIN, px, 0.01, 1000, 0.2);
            stock.addAll(s);
            px = s.get(s.size() - 1).close();
        }
        stock.addAll(session(TODAY, 11 * 60, px, 0.01, 1000, 0.2));
        double last = stock.get(stock.size() - 1).close(), ask = Math.round((last + 0.05) * 20) / 20.0;
        var in = change(v -> {
            v[0] = "NSE_EQ|INE002A01018"; v[1] = "RELIANCE shares"; v[2] = "NSE_EQ|INE002A01018"; v[3] = "RELIANCE"; v[4] = false;
            v[5] = "EQ"; v[6] = null; v[7] = 1; v[9] = ask - 0.05; v[10] = ask; v[11] = last; v[12] = 4000L; v[13] = 4000L; v[14] = 1.0;
            v[15] = 100; v[16] = ask; v[17] = ask - 1.5; v[18] = ask + 2.25; v[20] = stock; v[21] = stock; return v; });
        var r = run(in);
        assertTrue(r.checks().stream().anyMatch(c -> c.name().equals("expiry") && c.status() == Status.PASS && c.reason().contains("no expiry")), r.toText());
        assertFalse(r.checks().stream().anyMatch(c -> c.name().equals("option-vwap")), "no option-premium check for shares");
        assertTrue(!r.approved() || r.plan().startsWith("BUY 100 shares of RELIANCE (intraday)"), r.plan());
        var costs = r.checks().stream().filter(c -> c.name().equals("costs")).findFirst().orElseThrow();
        assertFalse(costs.reason().isEmpty(), "costs check present");
        double eq = CostModel.equityIntraday().roundTrip(500, 505, 100);
        assertTrue(eq > 60 && eq < 70, "intraday share round trip on INR 50,000 was " + eq);
        assertTrue(eq < CostModel.defaults().roundTrip(500, 505, 100), "share charges are below option charges on the same value");
    }

    /** Flat day at 25990 with yesterday's high at 26040: a call to 26070 has that high in the way (62% of the path). */
    static AuditInputs roomInputs(double target) {
        var daily = new ArrayList<Ohlcv>();
        for (int i = 0; i < 10; i++)
            daily.add(new Ohlcv(TODAY.minusDays(10 - i).atStartOfDay(Candles.IST).toInstant(), 25990, 26040, 25940, 25990, 0, 0));
        var und = session(TODAY, 11 * 60, 25990, 0, 0, 1);
        return change(v -> { v[21] = und; v[22] = daily; v[30] = 25970.0; v[31] = target; v[32] = 11 * 60 + 45; return v; });
    }

    static Check check(AuditReport r, String name) { return r.checks().stream().filter(c -> c.name().equals(name)).findFirst().orElse(null); }

    @Test void resistanceInTheWayGivesAWarningButNeverABlock() {
        var r = run(roomInputs(26070));
        var c = check(r, "room-to-target");
        assertNotNull(c, r.toText());
        assertEquals(Status.WARN, c.status(), c.reason());
        assertTrue(c.reason().contains("previous-day high"), c.reason());
        assertFalse(blocked(r, "room-to-target"));
    }

    @Test void clearPathToTheTargetPasses() {
        var c = check(run(roomInputs(26030)), "room-to-target");
        assertNotNull(c);
        assertEquals(Status.PASS, c.status(), c.reason());
    }
}
