package com.marketai.chart;

import com.marketai.audit.Candles;
import com.marketai.audit.Ohlcv;
import com.marketai.strategy.ScalpSetup;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * The picture of one underlying that the live chart draws: the same completed 5-minute candles, session VWAP and 9/20 EMAs that the AI agents are shown
 * (built with the same Candles and ScalpSetup code), plus the previous day's levels. Numbers are rounded to 2 decimals; a missing number is null.
 */
public final class ChartData {
    private ChartData() { }

    public record Bar(long t, double o, double h, double l, double c, double v, Double vwap, Double ema9, Double ema20) { }

    /** What the AI is told about this underlying right now (same formulas as the snapshot the agents get). */
    public record AiView(Double price, Double vwap, Double ema9, Double ema20, Double atr5, Double gapPct) { }

    public record Chart(String day, boolean sessionOpen, List<Bar> bars, Double prevHigh, Double prevLow, Double prevClose,
                        Double dayOpen, Double dayHigh, Double dayLow, Double live, AiView ai) { }

    /** null when there is no completed candle yet. live may be NaN (no fresh tick). */
    public static Chart build(List<Ohlcv> minutes, List<Ohlcv> daily, Instant now, double live) {
        if (minutes == null || minutes.isEmpty()) return null;
        var five = Candles.aggregate(minutes, 5, now);
        if (five.isEmpty()) return null;
        LocalDate day = Candles.day(five.get(five.size() - 1).time());
        var dayMinutes = Candles.forDay(minutes, day);
        int first = 0;
        while (first < five.size() && !Candles.day(five.get(first).time()).equals(day)) first++;
        var bars = new ArrayList<Bar>();
        for (int i = first; i < five.size(); i++) {
            var b = five.get(i);
            var closes = Candles.closes(five.subList(Math.max(0, i + 1 - 60), i + 1));
            Instant end = b.time().plus(Duration.ofMinutes(5));
            var upTo = new ArrayList<Ohlcv>();
            for (var m : dayMinutes) if (m.time().isBefore(end)) upTo.add(m);
            bars.add(new Bar(b.time().getEpochSecond(), r2(b.open()), r2(b.high()), r2(b.low()), r2(b.close()), b.volume(),
                    nn(ScalpSetup.sessionVwap(upTo)), nn(Candles.ema(closes, 9)), nn(Candles.ema(closes, 20))));
        }
        Double ph = null, pl = null, pc = null;
        var before = Candles.before(daily == null ? List.of() : daily, day);
        if (!before.isEmpty()) { var p = before.get(before.size() - 1); ph = r2(p.high()); pl = r2(p.low()); pc = r2(p.close()); }
        double open = dayMinutes.isEmpty() ? Double.NaN : dayMinutes.get(0).open(), hi = -1e18, lo = 1e18;
        for (var m : dayMinutes) { hi = Math.max(hi, m.high()); lo = Math.min(lo, m.low()); }
        var last = bars.get(bars.size() - 1);
        Double atr = null;
        if (five.size() >= 22) atr = nn(Candles.averageRange(five.subList(five.size() - 21, five.size() - 1), 20));
        double price = Double.isNaN(live) || live <= 0 ? last.c() : live;
        Double gap = pc == null || pc <= 0 || Double.isNaN(open) ? null : r2((open - pc) / pc * 100);
        var ai = new AiView(r2(price), last.vwap(), last.ema9(), last.ema20(), atr, gap);
        return new Chart(day.toString(), Candles.isSession(now), List.copyOf(bars), ph, pl, pc, nn(open),
                dayMinutes.isEmpty() ? null : r2(hi), dayMinutes.isEmpty() ? null : r2(lo), Double.isNaN(live) || live <= 0 ? null : r2(live), ai);
    }

    /** One paper trade as the chart draws it: where and when it started and ended on the underlying, its levels and how it ended. closedAt and exit are null while open. */
    public record Marker(String id, String rule, String option, String direction, String status, String outcome, long openedAt, Long closedAt,
                         double entry, double stop, double target, Double exit, Double r, Double rupees, long timeStopAt, Double trailStop) { }

    /** The trades to draw: pure conversion, nothing is invented (a missing close is null). */
    public static List<Marker> markers(List<com.marketai.strategy.ShadowTracker.Shadow> trades) {
        var out = new ArrayList<Marker>();
        for (var s : trades) {
            if (s.created == null) continue;
            boolean closed = "CLOSED".equals(s.status);
            out.add(new Marker(s.id == null ? "" : s.id.toString(), s.strategy, s.symbol, s.direction, s.status, s.outcome == null ? "" : s.outcome,
                    s.created.getEpochSecond(), closed && s.closed != null ? s.closed.getEpochSecond() : null,
                    r2(s.underlyingEntry), r2(s.underlyingStop), r2(s.underlyingTarget),
                    closed && s.exitUnderlying > 0 ? r2(s.exitUnderlying) : null, closed ? r2(s.r) : null,
                    closed && s.pnlKnown ? (double) Math.round(s.pnlInr) : null, s.timeStop == null ? 0 : s.timeStop.getEpochSecond(), trail(s)));
        }
        return out;
    }

    /** The stop after the trailing rule (breakeven after +1R, then 0.5R behind the best price) for an open trade, or null when it has not moved from the first stop. */
    static Double trail(com.marketai.strategy.ShadowTracker.Shadow s) {
        if (!"OPEN".equals(s.status) || s.bestUnderlying == 0 || s.underlyingStop == s.underlyingEntry) return null;
        double ts = com.marketai.strategy.ExitPolicy.trailedStop(!"PE".equals(s.direction), s.underlyingEntry, s.underlyingStop, s.bestUnderlying);
        return ts == s.underlyingStop ? null : r2(ts);
    }

    private static double r2(double v) { return Math.round(v * 100) / 100.0; }

    private static Double nn(double v) { return Double.isNaN(v) || Double.isInfinite(v) ? null : r2(v); }
}
