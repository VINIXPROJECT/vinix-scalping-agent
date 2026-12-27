package com.marketai.invest;

import com.marketai.audit.Ohlcv;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StockScreenTest {
    /** Daily bars: price drifts from start to end, volume constant, small daily range. */
    static List<Ohlcv> series(int n, double start, double end, double volume) {
        var out = new ArrayList<Ohlcv>();
        for (int i = 0; i < n; i++) {
            double c = start + (end - start) * i / (n - 1);
            out.add(new Ohlcv(Instant.EPOCH.plusSeconds(86400L * i), c, c * 1.01, c * 0.99, c, volume, 0));
        }
        return out;
    }

    @Test void tooLittleHistoryGivesNothing() {
        assertTrue(StockScreen.metrics("X", series(100, 10, 12, 1e6)).isEmpty());
    }

    @Test void steadyUptrendOfALiquidStockScoresWellWithSaneLevels() {
        var bars = series(300, 400, 560, 2e5); // value ~ 1.1e8 a day
        var m = StockScreen.metrics("GOOD", bars).orElseThrow();
        assertTrue(m.avgValue20() > StockScreen.MIN_VALUE_QUALITY);
        assertTrue(StockScreen.qualityScore(m) >= StockScreen.MIN_SCORE, "score " + StockScreen.qualityScore(m));
        var lv = StockScreen.levels(m, 0.12);
        assertTrue(lv.stop() < m.close(), "stop below price");
        assertTrue(lv.stop() >= m.close() * 0.88 - 0.01, "stop within the maximum risk");
        assertTrue(lv.target1() > m.close() && lv.target2() >= lv.target1());
        assertTrue(lv.target1() <= m.close() * 1.30 + 0.01);
    }

    @Test void illiquidStockIsNeverAQualityIdea() {
        var m = StockScreen.metrics("THIN", series(300, 400, 560, 100)).orElseThrow();
        assertEquals(0, StockScreen.qualityScore(m), 0.0001);
        assertTrue(StockScreen.quality(m).isEmpty());
    }

    @Test void downtrendIsNotAnIdea() {
        var m = StockScreen.metrics("DOWN", series(300, 600, 400, 2e5)).orElseThrow();
        assertTrue(StockScreen.qualityScore(m) < StockScreen.MIN_SCORE);
        assertEquals(0, StockScreen.pennyScore(m, 1000), 0.0001);
    }

    @Test void pennyFiltersAreHard() {
        // price 30, up from 20 over the year, liquid enough
        var up = StockScreen.metrics("PEN", series(300, 20, 30, 3e5)).orElseThrow(); // value ~ 9e6
        assertTrue(StockScreen.pennyScore(up, 50) > 0, "a rising penny stock under the limit scores");
        assertEquals(0, StockScreen.pennyScore(up, 25), 0.0001, "above the penny limit");
        var thin = StockScreen.metrics("THINPEN", series(300, 20, 30, 1e4)).orElseThrow(); // value ~ 3e5
        assertEquals(0, StockScreen.pennyScore(thin, 50), 0.0001, "too thin to get out of");
        var cheap = StockScreen.metrics("JUNK", series(300, 2, 4, 5e6)).orElseThrow();
        assertEquals(0, StockScreen.pennyScore(cheap, 50), 0.0001, "below the price floor");
    }

    @Test void aPumpedPennyStockIsRejected() {
        var bars = series(300, 20, 30, 3e5);
        var last = bars.get(299); var prev = bars.get(298);
        double c = prev.close() * 1.2; // +20% day inside the last month
        bars.set(299, new Ohlcv(last.time(), prev.close(), c * 1.01, prev.close(), c, last.volume(), 0));
        var m = StockScreen.metrics("PUMP", bars).orElseThrow();
        assertEquals(0, StockScreen.pennyScore(m, 50), 0.0001);
    }

    @Test void anIdeaAlwaysClearsTheRewardToRiskBar() {
        for (double end : new double[]{100.5, 120, 160, 220}) {
            var m = StockScreen.metrics("S", series(300, 100, end, 5e5)).orElseThrow();
            StockScreen.quality(m).ifPresent(p -> assertTrue(p.levels().rewardRisk() >= StockScreen.MIN_REWARD_RISK));
        }
    }

    @Test void universeFilterDropsFundsAndDashedSeries() {
        assertTrue(InvestUniverse.keep("RELIANCE", "RELIANCE INDUSTRIES LTD"));
        assertFalse(InvestUniverse.keep("NIFTYBEES", "NIPPON INDIA ETF NIFTY BEES"));
        assertFalse(InvestUniverse.keep("ABC-BE", "ABC LTD"));
        assertFalse(InvestUniverse.keep("", "x"));
        assertTrue(InvestUniverse.keep("GOLDIAM", "GOLDIAM INTERNATIONAL LTD"));
    }

    @Test void telegramTextHasLevelsAndHonestNotes() {
        var i = new InvestAgent.Idea("2026-12-22", "ABC", "ABC LTD", "PENNY", 30, 24, 34.5, 39, 1.5, 70, "BUY", 78, "Profit up three quarters.", List.of("thin trading"), "Debt low", 90, "12-24 months", false);
        String t = InvestAgent.format(i);
        assertTrue(t.contains("ABC (ABC LTD)") && t.contains("Nearby target Rs 34.50 (+15.0%)") && t.contains("Stop Rs 24.00 (-20.0%)"));
        assertTrue(t.contains("a guess, not a forecast") && t.contains("no web search") && t.contains("You place the order yourself"));
        var q = new InvestAgent.Idea("2026-12-22", "XYZ", "XYZ LTD", "QUALITY", 1500, 1400, 1600, 1700, 1.5, 70, "BUY", 80, "", List.of(), "", 0, "", true);
        String u = InvestAgent.format(q);
        assertFalse(u.contains("AI estimate") || u.contains("no web search"));
    }

    @Test void dailyScanIsAutomaticOnWeekdaysAfterTheClose() {
        var tue = java.time.LocalDate.of(2026, 12, 22); // a Tuesday
        assertFalse(InvestAgent.due(tue.atTime(10, 0), "", 0), "before the close");
        assertTrue(InvestAgent.due(tue.atTime(16, 31), "", 0));
        assertTrue(InvestAgent.due(tue.atTime(20, 5), "2026-12-21", 0), "app started late: still runs this evening");
        assertFalse(InvestAgent.due(tue.atTime(20, 5), "2026-12-22", 0), "already done today");
        assertFalse(InvestAgent.due(tue.atTime(23, 30), "", 0), "too late");
        assertFalse(InvestAgent.due(tue.atTime(17, 0), "", 3), "three failed tries are enough");
        assertFalse(InvestAgent.due(java.time.LocalDate.of(2026, 12, 26).atTime(17, 0), "", 0), "Saturday");
    }
}
