package com.marketai.signal;

import com.marketai.audit.*;
import com.marketai.controller.NseOptionsController;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.*;
import java.util.*;

/**
 * Replays the price part of the VWAP and EMA rules on past candles of the index futures: enter at the next candle's open, stop before target when one candle touches both, 15 minutes at most,
 * one trade at a time, costs taken off. Order flow, zones and option prices of the past are not stored, so those checks are missing here: a good result is a reason to go on with paper, no more.
 */
@Service
public class LabBacktest {
    public record Trade(Instant at, String rule, boolean put, String outcome, double r) {}
    /** Round-trip cost of an at-the-money index option, seen from the index: about this share of the index price. */
    static final double COST_PCT = 0.02;
    static final int FROM = 9 * 60 + 45, TO = 15 * 60;

    private final com.marketai.strategy.HistoryLoader loader; private final NseOptionsController nse; private final List<String> keys;
    private volatile Map<String, Object> last = Map.of("state", "IDLE"); private volatile boolean running;

    public LabBacktest(com.marketai.strategy.HistoryLoader loader, NseOptionsController nse, @Value("${strategy.underlyings:NSE_INDEX|Nifty 50,NSE_INDEX|Nifty Bank,BSE_INDEX|SENSEX}") String underlyings) {
        this.loader = loader; this.nse = nse; this.keys = Arrays.stream(underlyings.split(",")).map(String::trim).filter(k -> k.contains("_INDEX|")).toList();
    }

    public Map<String, Object> status() { return last; }
    public synchronized Map<String, Object> start() {
        if (running) return last; running = true; last = Map.of("state", "RUNNING", "note", "Loading candles");
        var t = new Thread(this::run, "lab-backtest"); t.setDaemon(true); t.start(); return last;
    }
    private void run() {
        try {
            var rows = new ArrayList<Map<String, Object>>(); var day = Candles.day(Instant.now()); var futures = nse.futures();
            for (String k : keys) {
                String f = futures.get(k); if (f == null) continue;
                var bars = loader.minutes(f, day.minusDays(60), day.minusDays(1), n -> last = Map.of("state", "RUNNING", "note", SignalDesk.symbol(k) + ": " + n));
                for (String rule : List.of(SignalDesk.VWAP, SignalDesk.EMA)) { var m = new LinkedHashMap<String, Object>(); m.put("symbol", SignalDesk.symbol(k)); m.put("rule", rule); m.putAll(summary(replay(bars, rule), bars)); rows.add(m); }
            }
            last = Map.of("state", "DONE", "at", Instant.now().toString(), "rows", rows, "costPct", COST_PCT);
        } catch (Exception e) { last = Map.of("state", "FAILED", "note", String.valueOf(e.getMessage())); } finally { running = false; }
    }

    /** Pure. bars: 1-minute candles with volume over many days. */
    static List<Trade> replay(List<Ohlcv> bars, String rule) {
        var out = new ArrayList<Trade>(); var days = new TreeMap<LocalDate, List<Integer>>(); for (int i = 0; i < bars.size(); i++) days.computeIfAbsent(Candles.day(bars.get(i).time()), d -> new ArrayList<>()).add(i);
        for (var e : days.entrySet()) {
            int first = e.getValue().get(0), end = e.getValue().get(e.getValue().size() - 1), free = first; int calls = 0;
            for (int i = first + 20; i < end; i++) {
                int minute = Candles.minuteOfDay(bars.get(i).time()); if (i < free || minute < FROM || minute >= TO || calls >= 6) continue;
                double range = Candles.averageRange(bars.subList(Math.max(first, i - 13), i + 1), 14); if (!(range > 0)) continue;
                boolean five = (minute - Candles.OPEN_MIN + 1) % 5 == 0; if (rule.equals(SignalDesk.EMA) && !five) continue;
                var v = VwapRead.read(bars.subList(first, i + 1), range); if (v == null || v.choppy() || v.side() == 0) continue;
                boolean put; double risk;
                var now = bars.get(i).time().plusSeconds(60);
                if (rule.equals(SignalDesk.VWAP)) { if (v.kind() == VwapRead.Kind.NONE) continue; put = v.side() < 0; risk = Math.max(0.8 * range, Math.abs(v.price() - v.stop())); }
                else {
                    var s = EmaCross.read(Candles.aggregate(bars.subList(Math.max(0, i - 1100), i + 1), 5, now)); if (s == null) continue;
                    var c = s.fresh(13, 26, 0); if (c == null) { var q = s.fresh(5, 13, 0); if (q != null && Boolean.valueOf(q.up()).equals(s.isAbove(13, 26))) c = q; }
                    if (c == null || (c.up() ? 1 : -1) != v.side()) continue; put = !c.up(); risk = 1.6 * range;
                }
                if (risk > 2.8 * range) continue;
                double in = bars.get(i + 1).open(); int s = put ? -1 : 1; double stop = in - s * risk, target = in + s * SignalDesk.REWARD * risk, exit = Double.NaN; String how = "Time"; int j = i + 1;
                for (; j <= Math.min(end, i + SignalDesk.MINUTES); j++) {
                    var b = bars.get(j); boolean hitStop = put ? b.high() >= stop : b.low() <= stop, hitTarget = put ? b.low() <= target : b.high() >= target;
                    if (hitStop) { exit = j > i + 1 && s * (b.open() - stop) < 0 ? b.open() : stop; how = "Stop"; break; } if (hitTarget) { exit = target; how = "Target"; break; } exit = b.close();
                }
                out.add(new Trade(bars.get(i + 1).time(), rule, put, how, s * (exit - in) / risk - in * COST_PCT / 100 / risk)); calls++; free = j + 1;
            }
        }
        return out;
    }
    static Map<String, Object> summary(List<Trade> t, List<Ohlcv> bars) {
        var m = new LinkedHashMap<String, Object>(); double win = 0, loss = 0; for (var x : t) if (x.r() > 0) win += x.r(); else loss -= x.r();
        m.put("days", bars.stream().map(b -> Candles.day(b.time())).distinct().count()); m.put("trades", t.size()); m.put("won", t.stream().filter(x -> x.r() > 0).count());
        m.put("averageR", t.isEmpty() ? null : (win - loss) / t.size()); m.put("profitFactor", loss > 0 ? win / loss : null);
        var later = t.subList((int) (t.size() * 0.6), t.size()); m.put("laterR", later.isEmpty() ? null : later.stream().mapToDouble(Trade::r).average().orElse(0)); // the newest part on its own: a result that lives only in the older days is luck
        m.put("verdict", t.size() < 30 ? "TOO_FEW" : win > loss ? "POSITIVE" : "NEGATIVE"); return m;
    }
}
