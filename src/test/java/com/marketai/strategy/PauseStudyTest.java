package com.marketai.strategy;

import com.marketai.audit.Ohlcv;
import com.marketai.strategy.ShadowTracker.Shadow;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PauseStudyTest {
    static Shadow sh(String rule, String sym, String dir, int hour, double r) {
        var s = new Shadow();
        s.strategy = rule; s.underlyingSymbol = sym; s.direction = dir; s.r = r; s.status = "CLOSED";
        s.created = LocalDateTime.of(2026, 12, 21, hour, 10).atZone(com.marketai.audit.Candles.IST).toInstant();
        return s;
    }

    static PauseStudy.Row row(List<PauseStudy.Row> rows, String dim, String bucket) {
        return rows.stream().filter(r -> r.dimension().equals(dim) && r.bucket().equals(bucket)).findFirst().orElse(null);
    }

    @Test void groupsResultsByRuleUnderlyingDirectionAndHour() {
        var t = new ArrayList<Shadow>();
        for (int i = 0; i < 4; i++) t.add(sh("Scalp call", "NIFTY", "CE", 10, i < 3 ? 1.0 : -1.0));
        for (int i = 0; i < 3; i++) t.add(sh("Opening-range breakout", "SBIN", "PE", 12, -1.0));
        var rows = PauseStudy.evidence(t);
        var rule = row(rows, "Rule", "Scalp call");
        assertEquals(4, rule.trades());
        assertEquals(3, rule.wins());
        assertEquals(75.0, rule.winRatePct(), 1e-9);
        assertEquals(0.5, rule.avgR(), 1e-9);
        assertEquals(-1.0, row(rows, "Underlying", "SBIN").avgR(), 1e-9);
        assertNotNull(row(rows, "Direction", "Up (calls or shares)"));
        assertNotNull(row(rows, "Direction", "Down (puts)"));
        assertEquals(4, row(rows, "Hour", "10:00 to 11:00").trades());
        assertEquals(3, row(rows, "Hour", "12:00 to 13:00").trades());
    }

    @Test void smallBucketsAreLeftOut() {
        var rows = PauseStudy.evidence(List.of(sh("A", "X", "CE", 10, 1), sh("A", "X", "CE", 10, 1)));
        assertTrue(rows.isEmpty());
    }

    @Test void headlineNamesTheBestAndWorstBucketsOrAdmitsTooLittleData() {
        var t = new ArrayList<Shadow>();
        for (int i = 0; i < 6; i++) t.add(sh("Good rule", "NIFTY", "CE", 10, 1.0));
        for (int i = 0; i < 6; i++) t.add(sh("Bad rule", "NIFTY", "CE", 13, -1.0));
        var h = PauseStudy.headline(PauseStudy.evidence(t));
        assertTrue(h.contains("Best:") && h.contains("Worst:"), h);
        assertTrue(h.contains("+1.00R"), h);
        assertTrue(h.contains("-1.00R"), h);
        assertTrue(PauseStudy.headline(PauseStudy.evidence(List.of(sh("A", "X", "CE", 10, 1), sh("A", "X", "CE", 10, 1), sh("A", "X", "CE", 10, 1)))).startsWith("Too few"));
    }

    @Test void dailyDigestDescribesTheRecentMove() {
        var bars = new ArrayList<Ohlcv>();
        for (int i = 0; i < 25; i++) {
            double c = 100 + i; // rising 1 a day
            bars.add(new Ohlcv(Instant.parse("2026-11-01T04:00:00Z").plusSeconds(86400L * i), c - 0.5, c + 1, c - 1, c, 0, 0));
        }
        var d = PauseStudy.digest("NIFTY", bars);
        assertEquals("NIFTY", d.get("symbol"));
        assertEquals(124.0, (Double) d.get("lastClose"), 1e-9);
        assertEquals(0.81, (Double) d.get("change1dPct"), 0.01);
        assertEquals(4.20, (Double) d.get("change5dPct"), 0.01);
        assertEquals("above", d.get("vsDaily20Average"));
        assertTrue((Double) d.get("positionIn20dRangePct") > 90);
        assertNull(PauseStudy.digest("X", bars.subList(0, 5)), "too few sessions");
        assertNull(PauseStudy.digest("X", null));
    }

    static List<Ohlcv> rising(int n) {
        var bars = new ArrayList<Ohlcv>();
        for (int i = 0; i < n; i++) {
            double c = 100 + i;
            bars.add(new Ohlcv(Instant.parse("2026-09-01T04:00:00Z").plusSeconds(86400L * i), c - 0.5, c + 1, c - 1, c, 0, 0));
        }
        return bars;
    }

    @Test void digestAddsEmaRsiAtrAndGapForLongHistories() {
        var d = PauseStudy.digest("NIFTY", rising(60));
        assertTrue(d.get("dailyTrend").toString().startsWith("up"), d.toString());
        assertEquals(100.0, (Double) d.get("rsi14"), 1e-9, "only up days");
        assertNotNull(d.get("ema50"));
        assertTrue((Double) d.get("atr14Pct") > 0);
        assertTrue((Double) d.get("avgGap10dPct") >= 0);
        assertNull(PauseStudy.digest("X", rising(10)).get("ema50"), "needs 50 sessions");
    }

    @Test void vixIsDescribedByLevelRegimeAndDirection() {
        var bars = new ArrayList<Ohlcv>();
        for (int i = 0; i < 30; i++) {
            double c = 12 + i * 0.4; // 12 .. 23.6 and rising
            bars.add(new Ohlcv(Instant.parse("2026-10-01T04:00:00Z").plusSeconds(86400L * i), c, c, c, c, 0, 0));
        }
        var v = PauseStudy.vix(bars);
        assertEquals(23.6, (Double) v.get("level"), 1e-9);
        assertTrue(v.get("regime").toString().startsWith("high"), v.toString());
        assertEquals("rising", v.get("direction"));
        assertEquals(100L, v.get("percentileInLast30Sessions"));
        assertNull(PauseStudy.vix(bars.subList(0, 4)));
    }
}
