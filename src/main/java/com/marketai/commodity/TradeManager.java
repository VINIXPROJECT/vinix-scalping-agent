package com.marketai.commodity;

import java.time.Instant;
import java.util.*;

/** Looks after an open trade: stop, target, stop to entry part of the way to the target, optional trailing after that. A stop only ever moves in the trade's favour. */
public final class TradeManager {
    public record Event(String kind, String text) { }
    private TradeManager() { }

    /** One live price. The stop is looked at first. */
    static List<Event> price(PaperTrade t, double p, Instant at, CommodityConfig k, CommoditySpec s) {
        if (!t.open() || !(p > 0)) return List.of(); t.last = p; excursion(t, p); t.checkedTo = at; var ev = new ArrayList<Event>();
        if (t.side * (p - t.stop) <= 0) { ev.add(close(t, slip(t, t.side > 0 ? Math.min(p, t.stop) : Math.max(p, t.stop), k, s), at, stopWord(t), k, s)); return ev; }
        if (t.side * (p - t.target) >= 0) { ev.add(close(t, t.target, at, "Target reached", k, s)); return ev; }
        trail(t, p, at, k, s, ev); return ev;
    }

    /**
     * One finished candle, used by the history test and to catch up after a break. Inside a candle the order of prices is not known,
     * so the worse order is taken: stop before target, and after the stop has moved to the entry a close behind it counts as stopped.
     */
    static List<Event> candle(PaperTrade t, double o, double h, double l, double c, Instant end, CommodityConfig k, CommoditySpec s) {
        if (!t.open()) return List.of(); var ev = new ArrayList<Event>(); double worst = t.side > 0 ? l : h, good = t.side > 0 ? h : l; t.last = c; excursion(t, worst); excursion(t, good); t.checkedTo = end;
        if (t.side * (worst - t.stop) <= 0) { ev.add(close(t, slip(t, t.side > 0 ? Math.min(o, t.stop) : Math.max(o, t.stop), k, s), end, stopWord(t), k, s)); return ev; }
        if (t.side * (good - t.target) >= 0) { ev.add(close(t, t.target, end, "Target reached", k, s)); return ev; }
        trail(t, good, end, k, s, ev);
        if (t.side * (c - t.stop) <= 0) ev.add(close(t, slip(t, t.stop, k, s), end, stopWord(t), k, s));
        return ev;
    }

    private static void excursion(PaperTrade t, double p) { if (t.risk > 0) { double r = t.side * (p - t.entry) / t.risk; t.mfeR = Math.max(t.mfeR, r); t.maeR = Math.max(t.maeR, -r); } }
    private static void trail(PaperTrade t, double p, Instant at, CommodityConfig k, CommoditySpec s, List<Event> ev) {
        if (t.side * (p - t.best) > 0) t.best = p; double r = t.side * (t.best - t.entry) / t.risk;
        double be = t.breakEvenAt != null ? t.breakEvenAt : k.breakEvenR; if (!t.stopAtEntry && be > 0 && r >= be - 1e-9) { t.stopAtEntry = true; move(t, t.entry, at, String.format(Locale.ROOT, be == Math.rint(be) ? "Price reached %.0f times the risk, stop moved to the entry price" : "Price reached %.1f times the risk, stop moved to the entry price", be), ev); }
        if (t.trail == null && k.trailFromR > 0 && r >= k.trailFromR) { double x = t.entry + t.side * (r - k.trailGapR) * t.risk; move(t, t.side > 0 ? s.down(x) : s.up(x), at, String.format(Locale.ROOT, "Trailing %.1f times the risk behind the best price", k.trailGapR), ev); }
    }
    /**
     * After a finished candle, for trades with their own exit plan: the trailing stop behind price or behind the last swing, the time limit and the signs of a turn. Returns the reason when the trade
     * should end now, else null. The stop itself is never loosened, and no model is asked.
     */
    static String bar(PaperTrade t, Tech base, int i, Instant end, CommoditySpec s, List<Event> ev) {
        if (!t.open() || base == null || i < 1) return null; var m = base.of(t.side); double a = m.s.atr[i], r = t.side * (t.best - t.entry) / t.risk;
        if (a > 0 && r >= 1 && ("atr".equals(t.trail) || "swing".equals(t.trail))) { double x = t.side * ("atr".equals(t.trail) ? t.side * t.best - 2 * a : m.lowest(i - 4, i) - 0.15 * a); move(t, t.side > 0 ? s.down(x) : s.up(x), end, "atr".equals(t.trail) ? "Trailing two normal candles behind the best price" : "Trailing behind the last swing", ev); }
        if (t.exitRule != null && end.isAfter(t.openedAt)) { double c = m.s.c[i]; if ("ema".equals(t.exitRule) && c < m.e20[i] && m.s.c[i - 1] < m.e20[i - 1]) return "Two closes beyond the 20 EMA"; if ("vwap".equals(t.exitRule) && c < m.vwap[i] && m.s.c[i - 1] < m.vwap[i - 1]) return "Two closes beyond the day's average price"; if ("momentum".equals(t.exitRule) && m.s.rsi[i] < 45 && m.s.rsi[i] < m.s.rsi[i - 1]) return "Momentum turned"; }
        return t.holdMinutes != null && !end.isBefore(t.openedAt.plusSeconds(60L * t.holdMinutes)) ? "Time limit" : null;
    }
    private static void move(PaperTrade t, double to, Instant at, String why, List<Event> ev) {
        if (t.side * (to - t.stop) <= 1e-9) return;
        t.stops.add(new PaperTrade.StopMove(at, t.stop, to, why)); t.stop = to; ev.add(new Event("STOP", why + " (" + to + ")"));
    }
    private static String stopWord(PaperTrade t) { return t.stops.isEmpty() ? "Stop hit" : t.stop == t.entry ? "Back at the entry price" : t.side * (t.initialStop - t.stop) >= 0 ? "Stop hit" : "Trailing stop hit"; }
    static double slip(PaperTrade t, double p, CommodityConfig k, CommoditySpec s) { double x = p - t.side * k.slippageTicks * s.tick(); return t.side > 0 ? s.down(x) : s.up(x); }

    static Event close(PaperTrade t, double exit, Instant at, String reason, CommodityConfig k, CommoditySpec s) {
        t.exit = exit; t.closedAt = at; t.exitReason = reason; t.status = "CLOSED"; t.last = exit; t.grossInr = t.gross(exit);
        t.costsInr = Risk.costs(s, k, t.side > 0 ? t.entry : exit, t.side > 0 ? exit : t.entry) * t.lots; t.netInr = t.grossInr - t.costsInr; t.r = t.side * (exit - t.entry) / t.risk; t.netR = t.riskInr > 0 ? t.netInr / t.riskInr : null;
        return new Event("CLOSED", reason + " at " + exit + ", " + (t.netInr < 0 ? "−" : "+") + Risk.inr(Math.abs(t.netInr)) + " after costs");
    }
}
