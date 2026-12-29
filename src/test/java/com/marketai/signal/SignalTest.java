package com.marketai.signal;

import com.marketai.audit.*;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** EMA crosses on finished candles, the VWAP picture, the evidence score and the history test. */
class SignalTest {
    static final LocalDate DAY = LocalDate.of(2026, 12, 28);
    static Instant at(LocalDate d, int minute) { return d.atTime(9, 15).plusMinutes(minute).atZone(Candles.IST).toInstant(); }
    static Ohlcv bar(int i, double o, double h, double l, double c, double v) { return new Ohlcv(at(DAY, i), o, h, l, c, v, 0); }
    static List<Ohlcv> closes(double... c) { var b = new ArrayList<Ohlcv>(); for (int i = 0; i < c.length; i++) b.add(bar(i, i == 0 ? c[0] : c[i - 1], Math.max(c[i], i == 0 ? c[0] : c[i - 1]), Math.min(c[i], i == 0 ? c[0] : c[i - 1]), c[i], 100)); return b; }
    static double[] join(double[]... p) { return Arrays.stream(p).flatMapToDouble(Arrays::stream).toArray(); }
    static double[] line(double from, double step, int n) { var d = new double[n]; for (int i = 0; i < n; i++) d[i] = from + step * i; return d; }

    @Test void aCrossIsFoundOnceOnTheCandleThatMadeIt() {
        var b = closes(join(line(200, -0.5, 60), line(171, 1, 30))); EmaCross.Cross first = null; int seen = 0;
        for (int n = 40; n <= b.size(); n++) { var c = EmaCross.read(b.subList(0, n)).fresh(5, 13, 0); if (c != null) { seen++; first = c; } }
        assertEquals(1, seen); assertTrue(first.up()); assertEquals("EMA 5 crossed above EMA 13", first.name());
        var s = EmaCross.read(b); assertEquals(first.at(), s.last().stream().filter(c -> c.fast() == 5).findFirst().orElseThrow().at(), "the same cross keeps its time later on"); assertEquals(Boolean.TRUE, s.isAbove(5, 13));
    }

    @Test void anAverageWithoutEnoughCandlesIsUnknown() {
        var s = EmaCross.read(closes(line(100, 1, 50))); assertNotNull(s.values().get(26)); assertNull(s.values().get(50)); assertNull(s.values().get(200)); assertNull(s.isAbove(50, 200)); assertEquals(2, s.known(), "26 against 50 needs more candles"); assertEquals(2, s.agreeing(true)); assertEquals(0, s.agreeing(false));
        assertNull(EmaCross.read(List.of()));
    }

    @Test void goldenAndDeathCross() {
        var golden = EmaCross.read(closes(join(line(1000, -1, 400), line(600, 2, 200)))).last().stream().filter(EmaCross.Cross::major).findFirst().orElseThrow(); assertTrue(golden.up()); assertEquals("Golden Cross", golden.name());
        var death = EmaCross.read(closes(join(line(600, 1, 400), line(1000, -2, 200)))).last().stream().filter(EmaCross.Cross::major).findFirst().orElseThrow(); assertFalse(death.up()); assertEquals("Death Cross", death.name());
    }

    @Test void vwapNamesWhatHappenedAndSitsOutAChoppyMarket() {
        var b = new ArrayList<Ohlcv>(); for (int i = 0; i < 40; i++) { double p = 100 - i * 0.25; b.add(bar(i, p + 0.2, p + 0.5, p - 0.5, p, 100)); }
        assertEquals(VwapRead.Kind.NONE, VwapRead.read(b, 1).kind()); assertEquals(-1, VwapRead.read(b, 1).side());
        double v = VwapRead.read(b, 1).vwap(); b.add(bar(40, v - 0.8, v + 1.2, v - 0.9, v + 1, 100)); var up = VwapRead.read(b, 1);
        assertEquals(VwapRead.Kind.BREAKOUT, up.kind()); assertTrue(up.stop() < up.vwap()); assertEquals(1, up.side());
        var trend = new ArrayList<Ohlcv>(); for (int i = 0; i < 30; i++) { double p = 100 + i * 0.3; trend.add(bar(i, p - 0.2, p + 0.4, p - 0.4, p, 100)); }
        double w = VwapRead.read(trend, 1).vwap(); trend.add(bar(30, w + 1, w + 1.1, w + 0.1, w + 0.9, 10)); w = VwapRead.read(trend, 1).vwap(); trend.add(bar(31, w + 0.3, w + 1.6, w + 0.2, w + 1.5, 10));
        assertEquals(VwapRead.Kind.REJECTION, VwapRead.read(trend, 1).kind(), "sellers were turned away at VWAP");
        var chop = new ArrayList<Ohlcv>(); for (int i = 0; i < 40; i++) { double p = 100 + (i % 4 < 2 ? 1 : -1); chop.add(bar(i, 200 - p, 101.2, 98.8, p, 100)); }
        assertTrue(VwapRead.read(chop, 1).choppy()); assertEquals(VwapRead.Kind.NONE, VwapRead.read(chop, 1).kind());
        assertNull(VwapRead.read(closes(line(100, 1, 30)).stream().map(x -> new Ohlcv(x.time(), x.open(), x.high(), x.low(), x.close(), 0, 0)).toList(), 1), "an index without volume has no VWAP");
    }

    @Test void unknownEvidenceEarnsNothingAndTheOptionMustAgree() {
        var all = LabScore.of(new LabScore.Input(1, 1, 3, 3, true, 1.0, 0.5, 1, 1.0, null, 2.0)); assertEquals(100, all.score()); assertTrue(all.ok());
        assertFalse(LabScore.of(new LabScore.Input(1, 1, 3, 3, true, null, null, null, null, null, null)).ok(), "price alone is not enough");
        assertEquals("the option is not rising with the index", LabScore.of(new LabScore.Input(1, 1, 3, 3, true, 1.0, 0.5, 1, 1.0, null, -1.0)).refusal());
        assertEquals("a zone on the other side is right in the way", LabScore.of(new LabScore.Input(1, 1, 3, 3, true, 1.0, 0.5, 1, 1.0, 0.5, 2.0)).refusal());
    }

    @Test void missingEvidenceIsNeverGoodEvidence() {
        assertEquals("the option's move of the last minute is not known", LabScore.of(new LabScore.Input(1, 1, 3, 3, true, 1.0, 0.5, 1, 1.0, null, null)).refusal());
        assertFalse(LabScore.of(new LabScore.Input(1, 1, 3, 3, true, 1.0, 0.5, 1, 1.0, null, Double.NaN)).ok()); assertFalse(LabScore.of(new LabScore.Input(1, 1, 3, 3, true, 1.0, 0.5, 1, 1.0, null, 0.0)).ok());
        var one = LabScore.of(new LabScore.Input(1, 1, 1, 1, true, 1.0, 0.5, 1, 1.0, null, 2.0)); assertEquals("only 1 of 3 EMA pairs are known", one.refusal());
        var two = LabScore.of(new LabScore.Input(1, 1, 2, 2, true, 1.0, 0.5, 1, 1.0, null, 2.0)); assertTrue(two.ok()); assertEquals(93, two.score(), "two known pairs earn two thirds, not all"); assertTrue(two.reasons().contains("2 of 3 EMA pairs agree, only 2 known"));
    }

    @Test void anOldOrForeignReadingIsNotUsed() {
        var candle = java.time.Instant.parse("2026-12-28T06:00:00Z"); var v = new SignalDesk.Seen("N", "F1", candle, null);
        assertNull(SignalDesk.vwapProblem(v, "N", "F1", candle.plusSeconds(90))); assertEquals("VWAP_STALE", SignalDesk.vwapProblem(v, "N", "F1", candle.plusSeconds(300))); assertEquals("VWAP_STALE", SignalDesk.vwapProblem(v, "N", "F1", candle.plusSeconds(86400)));
        assertEquals("VWAP_MISMATCH", SignalDesk.vwapProblem(v, "N", "F2", candle.plusSeconds(90)), "the contract rolled over"); assertEquals("VWAP_MISMATCH", SignalDesk.vwapProblem(v, "B", "F1", candle.plusSeconds(90))); assertEquals("VWAP_UNKNOWN", SignalDesk.vwapProblem(null, "N", "F1", candle));
        var e = new EmaCross.State(candle, 1, Map.of(), Map.of(), List.of()); assertNull(SignalDesk.emaProblem(e, candle.plusSeconds(500))); assertEquals("EMA_STALE", SignalDesk.emaProblem(e, candle.plusSeconds(900))); assertEquals("EMA_UNKNOWN", SignalDesk.emaProblem(null, candle));
        assertEquals("EMA_MISMATCH", SignalDesk.emaProblem(new EmaCross.State(candle.plusSeconds(60), 1, Map.of(), Map.of(), List.of()), candle.plusSeconds(500)), "not a 5-minute candle");
    }

    static com.marketai.strategy.ShadowTracker.Shadow won(String strategy, String version, int day, double r, Double vwap, Double ema) {
        var s = new com.marketai.strategy.ShadowTracker.Shadow(); s.strategy = strategy; s.version = version; s.created = java.time.Instant.parse("2026-12-01T06:00:00Z").plusSeconds(86400L * day); s.closed = s.created.plusSeconds(600); s.status = "CLOSED"; s.entry = 100; s.premiumStop = 90; s.quantity = 10; s.riskScale = 1; s.asTradedKnown = true; s.asTradedPnlInr = r * 100;
        s.facts = new HashMap<>(); if (vwap != null) s.facts.put("ctxVwap", vwap); if (ema != null) s.facts.put("ctxEma", ema); return s;
    }
    @Test void theScalperMayUseTheSignalsOnlyAfterProof() {
        var l = new ArrayList<com.marketai.strategy.ShadowTracker.Shadow>(); for (int i = 0; i < 36; i++) l.add(won("Lab", "v", i % 12, i % 3 == 0 ? -1 : 1.2, null, null));
        List<Map<String, Object>> good = List.of(Map.of("rule", "VWAP", "verdict", "POSITIVE", "laterR", 0.1), Map.of("rule", "VWAP", "verdict", "POSITIVE", "laterR", 0.2), Map.of("rule", "VWAP", "verdict", "NEGATIVE", "laterR", -0.2));
        assertEquals(true, LabGate.rule("x", "VWAP", "Lab", "v", l, good).get("passed")); assertEquals(false, LabGate.rule("x", "VWAP", "Lab", "v", l, List.of()).get("passed"), "past prices must be tested too"); assertEquals(false, LabGate.rule("x", "VWAP", "Lab", "v2", l, good).get("passed"), "other rule version");
        for (var s : l) s.overBudget = true; assertEquals(false, LabGate.rule("x", "VWAP", "Lab", "v", l, good).get("passed"), "over-budget trades prove nothing");
        var n = new ArrayList<com.marketai.strategy.ShadowTracker.Shadow>(); String sc = com.marketai.ai.AiTrader.SCALP; for (int i = 0; i < 20; i++) n.add(won(sc, "v", i, i % 4 == 0 ? -1 : 1, 1.0, 1.0)); for (int i = 0; i < 20; i++) n.add(won(sc, "v", i, i % 4 == 0 ? 1 : -1, -1.0, 0.0)); n.add(won(sc, "v", 1, 5, null, null));
        var p = LabGate.paired(n, "v"); assertEquals(40, p.get("trades"), "a trade without the reading is not in the comparison"); assertEquals(20, p.get("kept")); assertEquals("BETTER", p.get("verdict")); assertEquals("EARLY", LabGate.paired(n.subList(0, 10), "v").get("verdict"));
    }

    @Test void onRandomPricesTheHistoryTestFindsNoProfit() {
        var r = new Random(5); var b = new ArrayList<Ohlcv>(); double p = 25000; var d = LocalDate.of(2026, 9, 1); int days = 0;
        while (days < 60) { d = d.plusDays(1); if (d.getDayOfWeek().getValue() > 5) continue; days++; for (int i = 0; i < 375; i++) { double o = p, hi = p, lo = p; for (int k = 0; k < 12; k++) { p += r.nextGaussian() * 2; hi = Math.max(hi, p); lo = Math.min(lo, p); } b.add(new Ohlcv(at(d, i), o, hi, lo, p, 500 + r.nextInt(1000), 0)); } }
        for (String rule : List.of("VWAP", "EMA", "CROSS")) {
            var t = LabBacktest.replay(b, rule); double cost = 0, sum = 0; for (var x : t) sum += x.r(); var m = LabBacktest.summary(t, b);
            assertTrue(t.size() > (rule.equals("CROSS") ? 3 : 60), rule + " trades " + t.size()); assertTrue(sum / t.size() < (rule.equals("CROSS") ? 0.9 : 0.05), rule + " average " + sum / t.size()); if (!rule.equals("CROSS")) assertEquals("NEGATIVE", m.get("verdict"));
            for (int i = 1; i < t.size(); i++) assertTrue(t.get(i).at().isAfter(t.get(i - 1).at()));
            System.out.printf("random prices, %s: %d trades, %.3fR each after costs%n", rule, t.size(), sum / t.size());
        }
    }

    @Test void theSameEventIsToldOnce() {
        var n = new com.marketai.notice.Notices(new com.marketai.phase4.NoJournal()); var t = Instant.now();
        assertTrue(n.add("Golden Cross", "GOOD", "a", "b", "NIFTY", "k1", t)); assertFalse(n.add("Golden Cross", "GOOD", "a", "b", "NIFTY", "k1", t.plusSeconds(99))); assertTrue(n.add("x", "INFO", "a", null, null, "k2", t));
        assertEquals(2L, n.view(10).get("unread")); n.readAll(); assertEquals(0L, n.view(10).get("unread")); assertEquals(1, ((List<?>) n.view(1).get("items")).size());
    }
}
