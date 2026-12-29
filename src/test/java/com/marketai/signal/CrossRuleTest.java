package com.marketai.signal;

import com.marketai.ai.AiTrader;
import com.marketai.audit.*;
import com.marketai.phase4.*;
import com.marketai.strategy.ShadowTracker;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class CrossRuleTest {
    static final Instant END = LocalDate.of(2026, 12, 29).atTime(13, 0).atZone(Candles.IST).toInstant();
    /** Finished 5-minute candles from closing prices; the last one ends at END. */
    static List<Ohlcv> bars(List<Double> c, double wick) { var l = new ArrayList<Ohlcv>(); for (int i = 0; i < c.size(); i++) { double o = i == 0 ? c.get(0) : c.get(i - 1), x = c.get(i); l.add(new Ohlcv(END.minusSeconds(300L * (c.size() - i)), o, Math.max(o, x) + wick, Math.min(o, x) - wick, x, 0, 0)); } return l; }
    /** A slow move one way, then a clear one the other way that ends "after" candles after the cross. */
    static List<Double> path(boolean up, int after, double step, double tail) {
        int d = up ? 1 : -1; var c = new ArrayList<Double>(); double p = 25000; for (int i = 0; i < 340; i++) { p -= d * 1.2 + (i % 2 == 0 ? 4 : -4); c.add(p); }
        int since = -1; for (int i = 0; i < 200 && since < after; i++) { p += d * (since >= 0 ? tail : step) + (i % 2 == 0 ? 3 : -3); c.add(p); if (since >= 0) since++; else { var x = EmaCross.read(bars(c, 4)).fresh(50, 200, 0); if (x != null && x.up() == up) since = 0; } }
        return c;
    }
    static CrossRule.Read read(List<Double> c, String regime) { return CrossRule.read(bars(c, 4), c.get(c.size() - 1), regime, END.plusSeconds(20)); }

    @Test void waitsUntilTheAveragesAreApartThenHasAStopBehindTheLastSwing() {
        assertEquals("the last high or low is too far away for a stop", read(path(true, 4, 12, 12), "TREND").problem(), "a runaway move is not chased");
        for (boolean up : new boolean[]{true, false}) {
            var first = read(path(up, 0, 7, 7), "TREND"); assertNotNull(first); assertEquals(!up, first.put()); assertTrue(first.state() == CrossRule.State.WAIT || first.state() == CrossRule.State.READY, first.state() + " " + first.problem());
            CrossRule.Read ok = null; List<Double> c = null; for (int a = 0; a <= CrossRule.WAIT && ok == null; a++) { c = path(up, a, 7, 2); var r = read(c, "TREND"); if (r.state() == CrossRule.State.READY) ok = r; } assertNotNull(ok, "never ready");
            double spot = c.get(c.size() - 1), risk = Math.abs(spot - ok.stop()); int d = up ? 1 : -1; assertTrue(d * (spot - ok.stop()) > 0); assertEquals(2.0, Math.abs(ok.target() - spot) / risk, 1e-9, "its own target: twice the risk"); assertTrue(ok.apart() >= CrossRule.APART && ok.fastSlope() >= CrossRule.FAST_SLOPE);
            var b = bars(c, 4); double edge = up ? 1e9 : -1e9; for (var x : b.subList(b.size() - 6, b.size())) edge = up ? Math.min(edge, x.low()) : Math.max(edge, x.high()); assertTrue(d * (edge - ok.stop()) > 0, "the stop is behind the last swing");
            assertNull(read(path(up, CrossRule.WAIT + 2, 7, 7), "TREND"), "too old to follow");
        }
    }
    @Test void notInASidewaysOrQuietMarket() {
        List<Double> c = null; for (int a = 0; a <= CrossRule.WAIT; a++) { c = path(false, a, 7, 2); if (read(c, "TREND").state() == CrossRule.State.READY) break; }
        assertEquals("the market is going sideways", read(c, "SIDEWAYS").problem()); assertEquals("the market is barely moving", read(c, "LOW_VOLATILITY").problem()); assertEquals(CrossRule.State.SKIP, read(c, "SIDEWAYS").state());
int skipped = 0; for (int seed = 0; seed < 60; seed++) { // prices that go nowhere: averages cross, the rule stays out most of the time
            var rnd = new Random(seed); double x = 25000; var w = new ArrayList<Double>(); for (int i = 0; i < 420; i++) { x += (25000 - x) * 0.25 + rnd.nextGaussian() * 8; w.add(x); } var r = read(w, null); if (r != null && r.state() == CrossRule.State.READY) skipped++; }
        assertTrue(skipped <= 2, skipped + " entries in 60 flat markets");
    }
    @Test void anOppositeCrossEndsIt() {
        for (int d : new int[]{1, -1}) { var c = path(d > 0, 1, 4, 20); double p = c.get(c.size() - 1); for (int i = 0; i < 5; i++) { p -= d * 35; c.add(p); }
            var r = read(c, "TREND"); assertEquals(d < 0, r.put()); assertEquals(CrossRule.State.CANCELLED, r.state()); assertEquals("an opposite cross came before the entry", r.problem()); }
    }
    @Test void theSameCandlesGiveTheSameCrossAfterARestart() {
        var c = path(false, 2, 7, 7); var a = read(c, "TREND"); var b = read(new ArrayList<>(c), "TREND"); assertEquals(a, b); c.add(c.get(c.size() - 1) - 7); var later = CrossRule.read(bars(c, 4).stream().map(x -> new Ohlcv(x.time().plusSeconds(300), x.open(), x.high(), x.low(), x.close(), 0, 0)).toList(), c.get(c.size() - 1), "TREND", END.plusSeconds(320)); assertEquals(a.id(), later.id(), "one candle later it is still the same cross");
    }
    @Test void movedPriceIsCheckedAgain() {
        assertNull(CrossRule.invalid(true, 25050, 24900, 25000, 12)); assertNotNull(CrossRule.invalid(true, 25050, 24900, 25060, 12)); assertNotNull(CrossRule.invalid(true, 25050, 24990, 25000, 12)); assertNotNull(CrossRule.invalid(false, 24500, 26000, 25000, 12)); assertNotNull(CrossRule.invalid(true, Double.NaN, 24900, 25000, 12));
    }

    static final class Saved extends NoJournal { final Map<String, Object> m = new HashMap<>(); @Override public void save(String id, Object v) { m.put(id, v); } @Override public <T> Optional<T> load(String id, Class<T> t) { return Optional.ofNullable(t.cast(m.get(id))); } }
    @Test void aTradedCrossStaysTradedAfterARestart() {
        var j = new Saved(); var a = new SignalDesk(null, null, null, null, null, j, "NSE_INDEX|Nifty 50"); assertFalse(a.traded("N", SignalDesk.CROSS, "x")); a.markTraded("N", SignalDesk.CROSS, "x", END); assertTrue(a.traded("N", SignalDesk.CROSS, "x"));
        var b = new SignalDesk(null, null, null, null, null, j, "NSE_INDEX|Nifty 50"); assertTrue(b.traded("N", SignalDesk.CROSS, "x")); assertFalse(b.traded("N", SignalDesk.EMA, "x")); assertFalse(b.traded("B", SignalDesk.CROSS, "x"));
    }
    @Test void skipsAreKeptWithTheirReason() {
        var j = new Saved(); var desk = new SignalDesk(null, null, null, null, null, j, "NSE_INDEX|Nifty 50"); var r = read(path(false, 0, 7, 7), "SIDEWAYS");
        var no = SignalDesk.cross(r, p -> Map.of(), p -> 1.0); assertNotNull(no.refusal()); desk.outcome("NSE_INDEX|Nifty 50", no, no.refusal(), END); desk.outcome("NSE_INDEX|Nifty 50", no, no.refusal(), END.plusSeconds(60));
        var kept = new SignalDesk(null, null, null, null, null, j, "NSE_INDEX|Nifty 50").outcomes(); assertEquals(1, kept.size()); assertEquals(2, kept.get(0).times()); assertEquals(no.refusal(), kept.get(0).notTaken()); assertEquals("Death Cross", kept.get(0).idea().setup());
    }
    @Test void theOptionMustConfirmAndOrderFlowOnlyCounts() {
        CrossRule.Read ok = null; for (int a = 0; a <= CrossRule.WAIT && (ok == null || ok.state() != CrossRule.State.READY); a++) ok = read(path(false, a, 7, 2), "TREND");
        assertNull(SignalDesk.cross(ok, p -> Map.of("flowAgree", 0.0), p -> 1.0).refusal(), "order flow is written down, it does not decide"); assertNotNull(SignalDesk.cross(ok, p -> Map.of(), p -> null).refusal()); assertNotNull(SignalDesk.cross(ok, p -> Map.of(), p -> -0.5).refusal()); assertNotNull(SignalDesk.cross(ok, p -> Map.of("zoneAhead", 0.5), p -> 1.0).refusal());
    }

    static ShadowTracker.Shadow done(String strategy, String version, String symbol, String tag, double net, Double flow) {
        var s = new ShadowTracker.Shadow(); s.strategy = strategy; s.version = version; s.underlyingSymbol = symbol; s.crossTag = tag; s.created = END; s.closed = END.plusSeconds(600); s.pnlKnown = true; s.pnlInr = net; s.entry = 100; s.premiumStop = 90; s.quantity = 65; s.riskScale = 1; s.direction = "PE"; s.facts = flow == null ? Map.of() : Map.of("crossFlow", flow); return s;
    }
    @Test void everyIndexPairAndDirectionHasItsOwnResult() {
        assertEquals("50/200|DOWN", CrossStats.tag("Death Cross")); assertEquals("50/200|UP", CrossStats.tag("Golden Cross")); assertEquals("13/26|DOWN", CrossStats.tag("EMA 13 crossed below EMA 26")); assertNull(CrossStats.tag("VWAP bounce"));
        String x = AiTrader.LAB_CROSS, v = SignalDesk.CROSS_VERSION; var over = done(x, v, "NIFTY", "50/200|UP", 9000, 1.0); over.overBudget = true;
        var view = CrossStats.view(List.of(done(x, v, "NIFTY", "50/200|DOWN", 650, 1.0), done(x, v, "NIFTY", "50/200|DOWN", -325, 0.0), done(x, v, "NIFTY", "50/200|UP", -650, null), done(x, v, "BANKNIFTY", "50/200|DOWN", 100, 1.0), done(AiTrader.LAB_EMA, SignalDesk.EMA_VERSION, "NIFTY", "13/26|DOWN", 50, null), done(x, "cross-1", "NIFTY", "50/200|DOWN", 5000, 1.0), over));
        @SuppressWarnings("unchecked") var rows = (List<Map<String, Object>>) view.get("rows"); assertEquals(4, rows.size()); var n = rows.stream().filter(r -> r.get("symbol").equals("NIFTY") && r.get("name").equals("Death Cross")).findFirst().orElseThrow(); assertEquals(2, n.get("trades")); assertEquals(1, n.get("won")); assertEquals(325.0, (double) n.get("netInr"), 1e-9);
        @SuppressWarnings("unchecked") var f = (Map<String, Map<String, Object>>) (Map<?, ?>) view.get("flow"); assertEquals(4, f.get("all").get("trades")); assertEquals(2, f.get("agreed").get("trades")); assertEquals(1, f.get("against").get("trades")); assertEquals(1, ((Map<?, ?>) view.get("flow")).get("unknown")); assertEquals(true, ((Map<?, ?>) view.get("flow")).get("early"));
    }
}
