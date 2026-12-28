package com.marketai.audit;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/** Candle helpers. All session logic is IST, regular NSE/BSE derivative hours 09:15-15:30. */
public final class Candles {
    public static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    public static final int OPEN_MIN = 9 * 60 + 15;
    public static final int CLOSE_MIN = 15 * 60 + 30;

    private Candles() {}

    public static LocalDate day(Instant t) { return t.atZone(IST).toLocalDate(); }

    public static int minuteOfDay(Instant t) {
        var z = t.atZone(IST);
        return z.getHour() * 60 + z.getMinute();
    }

    public static boolean isSession(Instant now) {
        var z = now.atZone(IST);
        int m = z.getHour() * 60 + z.getMinute();
        return z.getDayOfWeek().getValue() <= 5 && m >= OPEN_MIN && m < CLOSE_MIN;
    }

    public static List<Ohlcv> forDay(List<Ohlcv> bars, LocalDate d) {
        var out = new ArrayList<Ohlcv>();
        if (bars != null) for (Ohlcv b : bars) if (day(b.time()).equals(d)) out.add(b);
        return out;
    }

    public static List<Ohlcv> before(List<Ohlcv> bars, LocalDate d) {
        var out = new ArrayList<Ohlcv>();
        if (bars != null) for (Ohlcv b : bars) if (day(b.time()).isBefore(d)) out.add(b);
        return out;
    }

    public static List<Double> closes(List<Ohlcv> bars) {
        var out = new ArrayList<Double>(bars.size());
        for (Ohlcv b : bars) out.add(b.close());
        return out;
    }

    /** Same EMA seeding as Momentum: seed with the first value, k = 2/(n+1). */
    public static double ema(List<Double> v, int n) {
        double k = 2.0 / (n + 1), e = v.get(0);
        for (int i = 1; i < v.size(); i++) e = v.get(i) * k + e * (1 - k);
        return e;
    }

    public static double sma(List<Double> v, int n) {
        int from = Math.max(0, v.size() - n);
        double s = 0;
        for (int i = from; i < v.size(); i++) s += v.get(i);
        return s / (v.size() - from);
    }

    /** Volume-weighted average price. NaN when there is no volume (indices). */
    public static double vwap(List<Ohlcv> bars) {
        double pv = 0, vol = 0;
        for (Ohlcv b : bars) {
            double typical = (b.high() + b.low() + b.close()) / 3.0;
            pv += typical * Math.max(0, b.volume());
            vol += Math.max(0, b.volume());
        }
        return vol <= 0 ? Double.NaN : pv / vol;
    }

    /** Minutes with no candle between the first and last candle of one day. */
    public static int missingMinutes(List<Ohlcv> dayBars) {
        if (dayBars.size() < 2) return 0;
        int first = minuteOfDay(dayBars.get(0).time());
        int last = minuteOfDay(dayBars.get(dayBars.size() - 1).time());
        return Math.max(0, (last - first + 1) - dayBars.size());
    }

    /** True range average (ATR, simple mean) of the last n candles: also counts a gap from the previous close. */
    public static double atr(List<Ohlcv> bars, int n) {
        int from = Math.max(1, bars.size() - n);
        double s = 0;
        for (int i = from; i < bars.size(); i++) {
            var b = bars.get(i); double pc = bars.get(i - 1).close();
            s += Math.max(b.high() - b.low(), Math.max(Math.abs(b.high() - pc), Math.abs(b.low() - pc)));
        }
        return bars.size() <= from ? 0 : s / (bars.size() - from);
    }

    /** Average high-low range of the last n candles. NOT the textbook ATR (see atr above): every stop, target and filter in the app is tuned on this one. */
    public static double averageRange(List<Ohlcv> bars, int n) {
        int from = Math.max(0, bars.size() - n);
        double s = 0;
        for (int i = from; i < bars.size(); i++) s += bars.get(i).high() - bars.get(i).low();
        return bars.size() == from ? 0 : s / (bars.size() - from);
    }

    /**
     * Builds n-minute candles from 1-minute candles, aligned to 09:15 IST, never crossing a day.
     * A bucket is returned only when it is complete (all n minutes present, and its end has passed).
     */
    public static List<Ohlcv> aggregate(List<Ohlcv> minutes, int n, Instant now) {
        var out = new ArrayList<Ohlcv>();
        LocalDate cd = null;
        int ci = -1, cnt = 0;
        Ohlcv first = null, last = null;
        double h = 0, l = 0, v = 0;
        for (Ohlcv b : minutes) {
            int mod = minuteOfDay(b.time());
            if (mod < OPEN_MIN || mod >= CLOSE_MIN) continue;
            LocalDate d = day(b.time());
            int idx = (mod - OPEN_MIN) / n;
            if (first != null && (!d.equals(cd) || idx != ci)) {
                emit(out, cd, ci, n, first, h, l, v, last, cnt, now);
                first = null;
            }
            if (first == null) { first = b; h = b.high(); l = b.low(); v = 0; cnt = 0; cd = d; ci = idx; }
            if (last != null && cnt > 0 && !b.time().equals(last.time().plusSeconds(60))) cnt = -1000000;
            h = Math.max(h, b.high());
            l = Math.min(l, b.low());
            v += b.volume();
            last = b;
            cnt++;
        }
        if (first != null) emit(out, cd, ci, n, first, h, l, v, last, cnt, now);
        return out;
    }

    private static void emit(List<Ohlcv> out, LocalDate d, int idx, int n, Ohlcv first, double h, double l,
                             double v, Ohlcv last, int cnt, Instant now) {
        Instant start = d.atTime(9, 15).plusMinutes((long) idx * n).atZone(IST).toInstant();
        Instant end = start.plusSeconds(60L * n);
        if (cnt == n && !end.isAfter(now) && first.time().equals(start) && last.time().equals(end.minusSeconds(60))) out.add(new Ohlcv(start, first.open(), h, l, last.close(), v, last.oi()));
    }
}
