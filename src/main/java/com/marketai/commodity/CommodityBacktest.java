package com.marketai.commodity;

import com.marketai.audit.Ohlcv;
import org.springframework.stereotype.Service;

import java.time.*;
import java.util.*;

/** Plays the same rules over past candles of the current contracts. Entry at the next candle's opening price, stop before target inside a candle, all costs taken off. */
@Service
public class CommodityBacktest {
    public record Row(String commodity, int frame, int days, int candles, CommodityStats stats, int signals, int refused, List<String> mainReasons, String note, String rules) { }
    /** The same rules over all four commodities. */
    public record Total(String rules, int frame, int trades, int won, double netInr, boolean inUse) { }

    private final CommodityConfig k; private final CommodityData data; private final InventoryWatch inventory; private volatile Map<String, Object> last = Map.of("state", "IDLE"); private volatile boolean running;
    public CommodityBacktest(CommodityConfig k, CommodityData data, InventoryWatch inventory) { this.k = k; this.data = data; this.inventory = inventory; }
    public Map<String, Object> status() { return last; }

    public synchronized Map<String, Object> start() {
        if (running) return last; running = true; last = Map.of("state", "RUNNING", "note", "Loading contracts"); var t = new Thread(this::all, "commodity-history-test"); t.setDaemon(true); t.start(); return last;
    }
    private void all() {
        try {
            if (!data.loggedIn()) throw new IllegalStateException("Log in to Upstox first"); var today = LocalDate.now(MarketHours.IST); var c = data.contracts(today, k.rollDays); var rows = new ArrayList<Row>();
            for (var s : CommoditySpec.ALL) for (int frame : new int[]{5, 15}) {
                last = Map.of("state", "RUNNING", "note", s.name() + ", " + frame + "-minute candles"); var x = c.get(s.id()); if (x == null) { rows.add(new Row(s.name(), frame, 0, 0, CommodityStats.of(s.name(), List.of(), k.hitRateGoal), 0, 0, List.of(), "No contract found", CrossStrategy.name(k.strategy))); continue; }
                try { var bars = data.candles(x.key(), frame, today.minusDays(k.historyDays), today.minusDays(1), false); for (var rule : CrossStrategy.RULES) rows.add(run(rule, s, frame, bars, k, inventory)); }
                catch (RuntimeException e) { rows.add(new Row(s.name(), frame, 0, 0, CommodityStats.of(s.name(), List.of(), k.hitRateGoal), 0, 0, List.of(), "Past prices could not be loaded", CrossStrategy.name(k.strategy))); }
            }
            last = Map.of("state", "DONE", "rows", rows, "totals", totals(rows, CrossStrategy.name(k.strategy)), "days", k.historyDays, "at", Instant.now(), "goal", k.hitRateGoal);
        } catch (Exception e) { if (e instanceof InterruptedException) Thread.currentThread().interrupt(); last = Map.of("state", "FAILED", "note", String.valueOf(e.getMessage())); } finally { running = false; }
    }

    static List<Total> totals(List<Row> rows, String inUse) {
        var out = new ArrayList<Total>(); for (var rule : CrossStrategy.RULES.stream().map(CrossStrategy::name).toList()) for (int f : new int[]{5, 15}) { var l = rows.stream().filter(r -> r.frame() == f && rule.equals(r.rules())).toList(); if (!l.isEmpty()) out.add(new Total(rule, f, l.stream().mapToInt(r -> r.stats().trades()).sum(), l.stream().mapToInt(r -> r.stats().won()).sum(), l.stream().mapToDouble(r -> r.stats().netInr()).sum(), rule.equals(inUse))); }
        return out;
    }
    static Row run(CommoditySpec s, int frame, List<Ohlcv> bars, CommodityConfig k, InventoryWatch inventory) { return run(k.strategy, s, frame, bars, k, inventory); }
    static Row run(String rule, CommoditySpec s, int frame, List<Ohlcv> bars, CommodityConfig k, InventoryWatch inventory) {
        var z = new Series(bars, k.ema); var tech = CrossStrategy.regime(rule) ? new Tech(bars, frame, 30, k.ema) : null; var trades = new ArrayList<PaperTrade>(); var signals = new HashMap<String, List<String>>(); var used = new HashSet<String>(); PaperTrade t = null; var close = closes(bars, frame);
        for (int i = 0; i < z.n; i++) {
            var day = z.at[i].atZone(MarketHours.IST).toLocalDate(); var end = z.at[i].plusSeconds(60L * frame); var shut = close.get(day);
            if (t != null) {
                TradeManager.candle(t, z.o[i], z.h[i], z.l[i], z.c[i], end, k, s);
                if (t.open() && (!end.isBefore(shut.minusSeconds(60L * k.squareOffBeforeClose)) || i == z.n - 1)) TradeManager.close(t, TradeManager.slip(t, z.c[i], k, s), end, "End of the trading day", k, s);
                if (t.open() && Duration.between(t.openedAt, end).toMinutes() >= k.maxHoldingMinutes) TradeManager.close(t, TradeManager.slip(t, z.c[i], k, s), end, "Time limit", k, s);
                if (!t.open()) t = null;
            }
            if (i + 1 >= z.n || !z.at[i + 1].atZone(MarketHours.IST).toLocalDate().equals(day)) continue;
            for (int side : new int[]{1, -1}) {
                var d = CrossStrategy.look(rule, z, i, side, k, s); if (tech != null) d = RegimeGate.apply(d, RegimeGate.check(tech, i, side, k.regimePolicy(), k.adx(s.id()), null)); if (d.state() != EmaFibStrategy.State.READY && d.state() != EmaFibStrategy.State.REFUSED) continue; var key = side + "|" + d.crossAt(); if (used.contains(key)) continue;
                var c = new ArrayList<>(d.checks()); var from = z.at[firstOfDay(z, i, day)].plusSeconds(60L * k.skipOpenMinutes); var to = shut.minusSeconds(60L * k.lastEntryBeforeClose);
                c.add(Check.of("Trading hours", !end.isBefore(from) && end.isBefore(to), "")); c.add(inventory.window(s.inventory(), end)); c.add(MarketHours.filter(z, i, end, k));
                double entry = z.o[i + 1] + side * k.slippageTicks * s.tick(); entry = side > 0 ? s.up(entry) : s.down(entry); double target = EmaFibStrategy.target(entry, d.stop(), side, k, s);
                c.addAll(CrossStrategy.fillChecks(rule, d, entry, target, k)); c.addAll(Risk.trade(s, k, side, entry, d.stop(), target)); c.addAll(Risk.day(s, k, trades, end, Risk.loss(s, k, side, entry, d.stop())));
                var bad = c.stream().filter(x -> !x.passed()).map(Check::name).toList(); if (!bad.isEmpty()) { signals.put(key, bad); continue; }
                used.add(key); signals.put(key, List.of()); var n = new PaperTrade(); n.id = "H" + trades.size(); n.commodity = s.id(); n.name = s.name(); n.side = side; n.perPoint = s.perPoint(); n.openedAt = end; n.entry = entry; n.stop = n.initialStop = d.stop(); n.target = target; n.risk = side * (entry - d.stop()); n.riskInr = Risk.loss(s, k, side, entry, d.stop()); n.best = n.last = entry; trades.add(n); t = n; break;
            }
        }
        var why = new HashMap<String, Integer>(); int no = 0; for (var b : signals.values()) if (!b.isEmpty()) { no++; for (var x : b) why.merge(x, 1, Integer::sum); }
        var top = why.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey())).limit(4).map(e -> e.getKey() + " (" + e.getValue() + ")").toList();
        return new Row(s.name(), frame, close.size(), z.n, CommodityStats.of(s.name(), trades, k.hitRateGoal), signals.size(), no, top, z.n < EmaFibStrategy.warmUp(k) + 50 ? "Too few candles for a test" : null, CrossStrategy.name(rule));
    }
    private static int firstOfDay(Series z, int i, LocalDate day) { while (i > 0 && z.at[i - 1].atZone(MarketHours.IST).toLocalDate().equals(day)) i--; return i; }
    /** The end of each day's last candle. */
    static Map<LocalDate, Instant> closes(List<Ohlcv> bars, int frame) { var m = new HashMap<LocalDate, Instant>(); for (var b : bars) m.put(b.time().atZone(MarketHours.IST).toLocalDate(), b.time().plusSeconds(60L * frame)); return m; }
}
