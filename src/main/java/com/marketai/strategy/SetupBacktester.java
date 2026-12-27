package com.marketai.strategy;

import com.marketai.audit.Candles;
import com.marketai.audit.Ohlcv;

import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

/**
 * Replays the exact live rule (OrbSetup or ScalpSetup) over months of 1-minute UNDERLYING candles.
 * At every step the rule is asked for a signal using only data up to that moment.
 * Entry: next 1-minute candle open after the breakout candle, plus slippage. Exits on 1-minute candles:
 * stop or target (stop first if both are touched in one candle), time stop, or square-off.
 * Results are in R (multiples of the underlying risk), net of an estimated cost in underlying points.
 * Day type (trend/range) uses the whole day and is for reporting only, never for signals.
 */
public final class SetupBacktester {
    private SetupBacktester() {}

    public record Exec(int timeStopMinutes, int squareOffMinute, double slippagePct, double costPoints) {}

    public record Trade(LocalDate day, OrbSetup.Dir dir, Instant entryTime, double entry, double stop, double target,
                        double exit, String exitReason, Instant exitTime, double r, double rNet, String dayType) {}

    public record Stats(int trades, double winRatePct, double avgR, double totalR, double profitFactor,
                        double maxDrawdownR, int worstLosingStreak) {
        static Stats of(List<Trade> ts) {
            int wins = 0, streak = 0, worst = 0;
            double total = 0, gw = 0, gl = 0, peak = 0, dd = 0;
            for (Trade t : ts) {
                total += t.rNet();
                if (t.rNet() > 0) { wins++; gw += t.rNet(); streak = 0; } else { gl -= t.rNet(); streak++; worst = Math.max(worst, streak); }
                peak = Math.max(peak, total);
                dd = Math.max(dd, peak - total);
            }
            int n = ts.size();
            return new Stats(n, n == 0 ? 0 : 100.0 * wins / n, n == 0 ? 0 : total / n, total,
                    gl == 0 ? (gw > 0 ? 99 : 0) : gw / gl, dd, worst);
        }
    }

    public record Result(String key, int sessions, LocalDate from, LocalDate to, Stats all, Map<String, Stats> byDayType,
                         Map<String, Stats> byDirection, Stats inSample, Stats outOfSample, Map<String, Stats> byMonth,
                         double avgRiskPoints, double costPoints, List<Trade> trades, String verdict, String verdictReason) {}

    /** A setup rule: given candles up to now (and completed daily candles before today), a signal or idle. */
    public interface Rule { OrbSetup.Signal at(List<Ohlcv> context, List<Ohlcv> dailyBefore, Instant now); }

    /** Opening-range breakout: checked at every completed 5-minute candle, at most once per direction per day. */
    public static Result run(String key, List<Ohlcv> minutes, OrbSetup.Params p, Exec e, int minTrades) {
        return run(key, minutes, (c, d, n) -> OrbSetup.evaluate(c, d, n, p), 5, 2, true, e, minTrades);
    }

    /**
     * Replays any rule. stepMinutes: how often the rule is asked (5 = every completed 5-minute candle, 1 = every
     * minute). maxPerDay: trades per day. oncePerDirection: at most one trade per direction per day.
     * Never more than one trade open at a time.
     */
    public static Result run(String key, List<Ohlcv> minutes, Rule rule, int stepMinutes, int maxPerDay,
                             boolean oncePerDirection, Exec e, int minTrades) {
        var days = new TreeMap<LocalDate, List<Ohlcv>>();
        for (Ohlcv b : minutes) {
            int m = Candles.minuteOfDay(b.time());
            if (m >= Candles.OPEN_MIN && m < Candles.CLOSE_MIN) days.computeIfAbsent(Candles.day(b.time()), k -> new ArrayList<>()).add(b);
        }
        var dayList = new ArrayList<>(days.keySet());
        var daily = new ArrayList<Ohlcv>();
        for (var d : dayList) daily.add(dayCandle(days.get(d)));
        var trades = new ArrayList<Trade>();
        double riskSum = 0;
        for (int di = 1; di < dayList.size(); di++) {
            LocalDate day = dayList.get(di);
            var bars = days.get(day);
            var context = new ArrayList<>(days.get(dayList.get(di - 1)));
            if (di >= 2) context.addAll(0, days.get(dayList.get(di - 2)));
            int ctxBase = context.size();
            context.addAll(bars);
            var dailyBefore = daily.subList(Math.max(0, di - 20), di);
            String dayType = dayType(daily.get(di));
            var used = EnumSet.noneOf(OrbSetup.Dir.class);
            Instant busyUntil = Instant.EPOCH;
            int dayTrades = 0;
            for (int i = 0; i < bars.size(); i++) {
                Ohlcv b = bars.get(i);
                int m = Candles.minuteOfDay(b.time());
                if ((m - Candles.OPEN_MIN + 1) % stepMinutes != 0) continue; // last minute of a step-minute candle
                Instant now = b.time().plusSeconds(61);
                if (now.isBefore(busyUntil) || dayTrades >= maxPerDay) continue;
                var sig = rule.at(context.subList(0, ctxBase + i + 1), dailyBefore, now);
                if (!sig.active() || (oncePerDirection && used.contains(sig.dir())) || i + 1 >= bars.size()) continue;
                used.add(sig.dir());
                dayTrades++;
                var t = simulate(day, sig, bars, i + 1, e, dayType);
                if (t == null) continue;
                trades.add(t);
                riskSum += sig.riskPts();
                busyUntil = t.exitTime().plusSeconds(60);
            }
        }
        var byType = new LinkedHashMap<String, Stats>();
        for (String ty : List.of("Trend day", "Range day")) byType.put(ty, Stats.of(trades.stream().filter(t -> t.dayType().equals(ty)).toList()));
        var byDir = new LinkedHashMap<String, Stats>();
        for (var d : OrbSetup.Dir.values()) byDir.put(d.name(), Stats.of(trades.stream().filter(t -> t.dir() == d).toList()));
        var byMonth = new LinkedHashMap<String, Stats>();
        var months = new TreeMap<String, List<Trade>>();
        for (Trade t : trades) months.computeIfAbsent(t.day().toString().substring(0, 7), k -> new ArrayList<>()).add(t);
        months.forEach((k, v) -> byMonth.put(k, Stats.of(v)));
        LocalDate split = dayList.isEmpty() ? null : dayList.get((int) Math.floor(dayList.size() * 0.7));
        var in = trades.stream().filter(t -> split == null || t.day().isBefore(split)).toList();
        var out = trades.stream().filter(t -> split != null && !t.day().isBefore(split)).toList();
        Stats all = Stats.of(trades), ins = Stats.of(in), outs = Stats.of(out);
        String verdict, why;
        if (all.trades() < minTrades) { verdict = "WARN"; why = all.trades() + " trades is too few to judge (need " + minTrades + ")"; }
        else if (all.avgR() <= 0) { verdict = "BLOCK"; why = String.format(Locale.ROOT, "Loses %.2fR per trade after costs", -all.avgR()); }
        else if (outs.trades() >= 10 && outs.avgR() <= 0) { verdict = "WARN"; why = String.format(Locale.ROOT, "Profitable overall, but the most recent 30%% of days lost %.2fR per trade", -outs.avgR()); }
        else { verdict = "PASS"; why = String.format(Locale.ROOT, "Positive after costs: %.2fR per trade over %d trades", all.avgR(), all.trades()); }
        return new Result(key, dayList.size(), dayList.isEmpty() ? null : dayList.get(0), dayList.isEmpty() ? null : dayList.get(dayList.size() - 1),
                all, byType, byDir, ins, outs, byMonth, trades.isEmpty() ? 0 : riskSum / trades.size(), e.costPoints(),
                List.copyOf(trades), verdict, why);
    }

    private static Trade simulate(LocalDate day, OrbSetup.Signal s, List<Ohlcv> bars, int start, Exec e, String dayType) {
        boolean ce = s.dir() == OrbSetup.Dir.CE;
        Ohlcv first = bars.get(start);
        double slip = first.open() * e.slippagePct() / 100.0;
        double entry = ce ? first.open() + slip : first.open() - slip;
        double risk = Math.abs(entry - s.stop());
        if (!(risk > 0) || (ce ? entry <= s.stop() : entry >= s.stop())) return null; // gapped through the stop
        double target = ce ? entry + (s.target() - s.entryRef()) : entry - (s.entryRef() - s.target());
        Instant timeStop = first.time().plusSeconds(60L * e.timeStopMinutes());
        double exit = Double.NaN;
        String reason = "";
        Instant exitTime = null;
        for (int k = start; k < bars.size(); k++) {
            Ohlcv b = bars.get(k);
            boolean hitStop = ce ? b.low() <= s.stop() : b.high() >= s.stop();
            boolean hitTarget = ce ? b.high() >= target : b.low() <= target;
            if (hitStop) { exit = ce ? Math.min(s.stop(), b.open()) - slip : Math.max(s.stop(), b.open()) + slip; reason = "Stop"; exitTime = b.time(); break; }
            if (hitTarget) { exit = ce ? Math.max(target, b.open()) - slip : Math.min(target, b.open()) + slip; reason = "Target"; exitTime = b.time(); break; }
            int m = Candles.minuteOfDay(b.time());
            if (!b.time().isBefore(timeStop) || m + 1 >= e.squareOffMinute() || k == bars.size() - 1) {
                exit = ce ? b.close() - slip : b.close() + slip; reason = !b.time().isBefore(timeStop) ? "Time stop" : "Square-off"; exitTime = b.time(); break;
            }
        }
        if (Double.isNaN(exit)) return null;
        double r = (ce ? exit - entry : entry - exit) / risk;
        double rNet = r - e.costPoints() / risk;
        return new Trade(day, s.dir(), first.time(), entry, s.stop(), target, exit, reason, exitTime, r, rNet, dayType);
    }

    static Ohlcv dayCandle(List<Ohlcv> bars) {
        double h = -Double.MAX_VALUE, l = Double.MAX_VALUE, v = 0;
        for (Ohlcv b : bars) { h = Math.max(h, b.high()); l = Math.min(l, b.low()); v += b.volume(); }
        return new Ohlcv(bars.get(0).time(), bars.get(0).open(), h, l, bars.get(bars.size() - 1).close(), v, 0);
    }

    /** Trend day: the day's net move is at least half its high-low range. */
    static String dayType(Ohlcv d) {
        double range = d.high() - d.low();
        return range > 0 && Math.abs(d.close() - d.open()) / range >= 0.5 ? "Trend day" : "Range day";
    }
}
