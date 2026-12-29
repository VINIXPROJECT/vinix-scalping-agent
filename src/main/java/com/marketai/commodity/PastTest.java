package com.marketai.commodity;

import com.marketai.audit.Ohlcv;

import java.time.*;
import java.util.*;

/**
 * Plays strategy configurations over past candles with the same checks, costs and exits as live paper trading. A signal comes from a finished candle, the order is filled at the opening price of the
 * next one plus half the assumed spread and the slippage, and inside a candle the stop counts before the target. Nothing here reads a later candle to decide an earlier one.
 */
final class PastTest {
    /** One commodity's candles, ready to play. */
    static final class Market {
        final CommoditySpec spec; final Map<String, Tech> t = new HashMap<>(); final Stitch.Row row; final Map<Long, Instant> close = new HashMap<>(), open = new HashMap<>(); private final int orMinutes;
        Market(CommoditySpec spec, Stitch.Row row, int orMinutes) { this.spec = spec; this.row = row; this.orMinutes = orMinutes; for (var b : row.bars()) { long d = Tech.day(b.time()); open.putIfAbsent(d, b.time()); close.put(d, b.time().plusSeconds(300)); } }
        Tech tech(int frame, int ema) { return t.computeIfAbsent(frame + "|" + ema, x -> new Tech(frame == 5 ? row.bars() : Tech.bigger(row.bars(), frame), frame, orMinutes, ema)); }
    }
    /** A setup that was left out, and what would have come of it. */
    record Left(String configId, String commodity, Instant at, List<String> checks, Double wouldR, Double wouldInr) { }
    record Result(Plan plan, List<PaperTrade> trades, List<Left> left, int ideas) { }

    private final List<Market> markets; private final CommodityConfig k; private final LabConfig c; private final InventoryWatch inventory; private final Map<String, List<Object[]>> ideas = new HashMap<>();
    PastTest(List<Market> markets, CommodityConfig k, LabConfig c, InventoryWatch inventory) { this.markets = markets; this.k = k; this.c = c; this.inventory = inventory; }

    /** The ideas of a family do not depend on what is done with them, so they are found once and used by every configuration. */
    private List<Object[]> ideas(Plan p) {
        return ideas.computeIfAbsent(p.ideas(), x -> {
            var l = new ArrayList<Object[]>(); for (var m : markets) { var t = m.tech(p.frame(), p.emaPeriod()); for (int i = 0; i + 1 < t.n; i++) { if (t.first[i + 1] != t.first[i]) continue; var u = p.family().look(t, i, p.side(), k, m.spec, null); if (u != null) l.add(new Object[]{m, u}); } }
            l.sort(Comparator.comparing((Object[] o) -> ((Market) o[0]).tech(p.frame(), p.emaPeriod()).end(((Family.Setup) o[1]).i()))); return l;
        });
    }
    Result run(Plan p) {
        var trades = new ArrayList<PaperTrade>(); var left = new LinkedHashMap<String, Left>(); var used = new HashSet<String>(); var all = ideas(p); var keys = new HashSet<String>();
        for (var o : all) {
            var m = (Market) o[0]; var u = (Family.Setup) o[1]; var s = m.spec; var t = m.tech(p.frame(), p.emaPeriod()); int i = u.i(); var key = s.id() + "|" + u.origin(); keys.add(key); if (used.contains(key)) continue; var now = t.end(i); long day = Tech.day(t.s.at[i]);
            var date = LocalDate.ofEpochDay(day); var exp = m.row.expiry().get(date); Integer dte = exp == null ? null : (int) (exp.toEpochDay() - day);
            var x = LabRules.scene(s, t, m.tech(p.frame() * 3 > 15 ? 60 : 15, 50), i, c, null, dte, LabRules.event(s, inventory.calendar(), now, k)); double stop = LabRules.stop(p, u, x), entry = fill(s, p.side(), t.s.o[i + 1]), target = LabRules.target(p, entry, stop, s);
            var checks = new ArrayList<>(LabRules.before(p, u, x, stop, k, c)); var shut = m.close.get(day); checks.add(Check.of("Trading hours", !now.isBefore(m.open.get(day).plusSeconds(60L * k.skipOpenMinutes)) && now.isBefore(shut.minusSeconds(60L * k.lastEntryBeforeClose)), "")); checks.add(inventory.window(s.inventory(), now)); checks.add(MarketHours.filter(t.s, i, now, k));
            checks.addAll(LabRules.after(p, u, x, entry, stop, target, k, c)); double margin = Account.margin(s, c, entry, null), loss = Risk.loss(s, k, p.side(), entry, stop); boolean valid = p.side() * (entry - stop) > 0;
            var own = new ArrayList<>(checks); own.addAll(Risk.day(s, k, trades, now, loss)); own.addAll(Account.money(s, c, trades, now, p.side(), loss, margin)); var bad = own.stream().filter(q -> !q.passed()).map(Check::name).distinct().toList();
            if (!bad.isEmpty()) { PaperTrade w = valid ? play(p, u, x, m, entry, stop, target, margin) : null; left.put(key, new Left(p.id(), s.id(), now, bad, w == null || !(w.riskInr > 0) ? null : w.netInr / w.riskInr, w == null ? null : w.netInr)); continue; }
            used.add(key); left.remove(key); trades.add(play(p, u, x, m, entry, stop, target, margin));
        }
        return new Result(p, trades, List.copyOf(left.values()), keys.size());
    }
    private double ticks(CommoditySpec s) { return k.slippageTicks + c.tune.get(s.id()).spreadTicks / 2; }
    private double fill(CommoditySpec s, int side, double open) { double v = open + side * ticks(s) * s.tick(); return side > 0 ? s.up(v) : s.down(v); }

    private PaperTrade play(Plan p, Family.Setup u, LabRules.Scene x, Market m, double entry, double stop, double target, double margin) {
        var s = m.spec; var b = x.t(); int i = u.i(); var now = b.end(i); var t = LabRules.trade(p, u, x, entry, stop, target, now, k, c, margin, null); long day = Tech.day(b.s.at[i]); var end = m.close.get(day).minusSeconds(60L * k.squareOffBeforeClose); var report = LabRules.reportExit(s, inventory.calendar(), now); t.exitQuality = "SIMULATED";
        for (int j = i + 1; j < b.n && t.open(); j++) {
            var at = b.end(j); if (Tech.day(b.s.at[j]) != day) { TradeManager.close(t, TradeManager.slip(t, b.s.c[j - 1], k, s), b.end(j - 1), "End of the trading day", k, s); break; }
            var ev = new ArrayList<TradeManager.Event>(); TradeManager.candle(t, b.s.o[j], b.s.h[j], b.s.l[j], b.s.c[j], at, k, s); if (!t.open()) break; var why = TradeManager.bar(t, b, j, at, s, ev);
            if (why == null && report != null && !at.isBefore(report)) why = "Before the inventory report"; if (why == null && (!at.isBefore(end) || j == b.n - 1)) why = "End of the trading day"; if (why != null) TradeManager.close(t, TradeManager.slip(t, b.s.c[j], k, s), at, why, k, s);
        }
        if (t.open()) TradeManager.close(t, TradeManager.slip(t, b.s.c[b.n - 1], k, s), b.end(b.n - 1), "End of the candles", k, s);
        t.slippageInr = (ticks(s) + ("Target reached".equals(t.exitReason) ? 0 : k.slippageTicks)) * s.tick() * s.perPoint(); if (!s.inventory().isEmpty()) { var next = inventory.calendar().next(s.inventory(), t.openedAt); if (!next.isAfter(t.closedAt)) t.event = "DURING"; } return t;
    }

    static List<PaperTrade> between(List<PaperTrade> l, long from, long to) { return l.stream().filter(t -> { long d = Tech.day(t.openedAt); return d >= from && d < to; }).toList(); }
}
