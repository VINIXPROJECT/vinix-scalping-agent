package com.marketai.commodity;

import java.time.*;
import java.util.*;

/**
 * What every lab strategy must pass, before the order and again at the price really paid. The live paper desk and the test on past prices call the same methods, so a result of one means the same as a
 * result of the other. Each line shows the value and the limit. Pure; no model has a say here.
 */
final class LabRules {
    private LabRules() { }
    /** Everything known about one commodity at the end of candle i. up = the bigger candles; flow = null when there is no live feed (always so on past prices). */
    record Scene(CommoditySpec spec, Tech t, Tech up, int i, Regime regime, FlowView flow, Integer daysToExpiry, String event) { }

    static Scene scene(CommoditySpec spec, Tech t, Tech up, int i, LabConfig c, FlowView flow, Integer daysToExpiry, String event) { return new Scene(spec, t, up, i, Regime.read(t, i, c.tune.get(spec.id()).adxTrend), flow, daysToExpiry, event); }

    static double stop(Plan p, Family.Setup u, Scene x) {
        if (p.stop().equals("own")) return u.stop(); var m = x.t.of(p.side()); double a = m.s.atr[x.i], v = p.side() * (p.stop().equals("swing") ? m.lowest(x.i - 4, x.i) - 0.15 * a : m.s.c[x.i] - 1.5 * a); return p.side() > 0 ? x.spec.down(v) : x.spec.up(v);
    }
    static double target(Plan p, double entry, double stop, CommoditySpec s) { double v = entry + p.targetR() * (entry - stop); return p.side() > 0 ? s.up(v) : s.down(v); }

    /** Before the order: is this the right market for the rule, and is there anything to trade for? */
    static List<Check> before(Plan p, Family.Setup u, Scene x, double stop, CommodityConfig k, LabConfig c) {
        var l = new ArrayList<Check>(u.own()); var tune = c.tune.get(x.spec.id()); var f = p.family(); var m = x.t.of(p.side()); int i = x.i; double a = m.s.atr[i], price = m.s.c[i];
        l.add(Check.of("Signal", true, u.why())); if (p.gated()) l.addAll(RegimeGate.check(x.t, i, p.side(), p.gate(), c.tune.get(x.spec.id()).adxTrend, x.up).checks()); else if (p.regime()) l.add(Check.of("Market type", f.fits(x.regime, p.side()), x.regime.label + (f.fits(x.regime, p.side()) ? "" : ": not a market for this strategy")));
        l.add(stopCheck("Stop distance", p, u.price(), stop, a, k));
        if (!f.baseline) {
            l.add(volume(f, m, i, tune)); if (f != Family.RANGE && f != Family.SWEEP) { double e = Math.abs(price - m.e20[i]) / a; l.add(Check.of("Not too far gone", e <= tune.maxStretch, String.format(Locale.ROOT, "%.1f normal candles from the 20 EMA (limit %.1f)", e, tune.maxStretch))); }
            if (f.trend()) {
                double w = Double.isFinite(m.vwap[i]) ? (price - m.vwap[i]) / a : Double.NaN; l.add(!Double.isFinite(w) ? Check.unknown("Day's average price", "Not known: no volume yet") : Check.of("Day's average price", w >= 0 && w <= 3 * tune.maxStretch, String.format(Locale.ROOT, "%.1f normal candles beyond it (needs 0 to %.1f)", w, 3 * tune.maxStretch)));
                l.add(Check.of("Slope of the EMA", m.slope[i] > 0, String.format(Locale.ROOT, "%+.3f normal candles per candle (needs above 0)", m.slope[i]))); l.add(Check.of("Not choppy", x.t.crosses[i] <= c.maxCrosses, x.t.crosses[i] + " crosses of the 50 EMA in 40 candles (limit " + c.maxCrosses + ")"));
                int up = x.up == null ? 0 : p.side() * x.up.trend(x.t.end(i)); l.add(Check.of("Bigger candles", up >= 0, up > 0 ? "Same direction" : up < 0 ? "They point the other way" : "No clear direction")); l.add(Check.of("Momentum", m.s.rsi[i] >= 50, String.format(Locale.ROOT, "RSI %.0f on this side (needs 50)", m.s.rsi[i])));
            }
        }
        if (p.flow()) { Double g = x.flow == null ? null : x.flow.of(p.side()).agree(); l.add(g == null ? Check.unknown("Order flow (estimated)", "Not enough seen") : Check.of("Order flow (estimated)", g > 0, String.format(Locale.ROOT, "%+.0f%% of the signs agree (needs above 0)", g * 100))); }
        l.add(x.daysToExpiry == null ? Check.unknown("Days to expiry", "Not known") : Check.of("Days to expiry", x.daysToExpiry >= k.rollDays, x.daysToExpiry + " days left (needs " + k.rollDays + ")")); return l;
    }
    private static Check volume(Family f, Tech m, int i, LabConfig.Tune tune) { double v = m.s.volumeRatio(i); return !Double.isFinite(v) ? Check.unknown("Volume", "Not known") : Check.of("Volume", v >= tune.minVolume, String.format(Locale.ROOT, "%.1f times the usual (needs %.1f)", v, tune.minVolume)); }
    private static Check stopCheck(String name, Plan p, double entry, double stop, double atr, CommodityConfig k) {
        double r = p.side() * (entry - stop) / atr, least = p.family() == Family.EMA50_CROSS ? k.crossMinStopAtr : 0.5; return Check.of(name, r >= least - 1e-9 && r <= k.maxStopAtr + 1e-9, r <= 0 ? "The stop is on the wrong side of the price" : String.format(Locale.ROOT, "%.2f normal candles (needs %.1f to %.0f)", r, least, k.maxStopAtr));
    }

    /** At the price paid: the same questions again, now with real numbers. */
    static List<Check> after(Plan p, Family.Setup u, Scene x, double entry, double stop, double target, CommodityConfig k, LabConfig c) {
        var l = new ArrayList<Check>(); double a = x.t.s.atr[x.i]; l.add(stopCheck("Stop after the fill", p, entry, stop, a, k)); double ran = p.side() * (entry - u.price()) / a; l.add(Check.of("Price has not run away", ran <= 0.5, String.format(Locale.ROOT, "%.2f normal candles from the signal (limit 0.5)", ran)));
        if (!p.family().baseline) { double e = Math.abs(entry - x.t.e20[x.i]) / a, max = c.tune.get(x.spec.id()).maxStretch + 0.25; if (p.family() != Family.RANGE && p.family() != Family.SWEEP) l.add(Check.of("Not too far gone after the fill", e <= max, String.format(Locale.ROOT, "%.1f normal candles from the 20 EMA (limit %.1f)", e, max))); double room = room(x, p.side(), entry, stop); l.add(Check.of("Room to the target", room >= c.minRoom * p.targetR(), room >= 90 ? "No known level in the way" : String.format(Locale.ROOT, "Next known level %.1f times the risk away (needs %.1f)", room, c.minRoom * p.targetR()))); }
        l.addAll(Risk.trade(x.spec, k, p.side(), entry, stop, target, p.targetR(), p.minNetR())); return l;
    }
    /** How many times the risk until the next known level in the way; 99 = none known. */
    static double room(Scene x, int side, double entry, double stop) { var m = x.t.of(side); double e = side * entry, r = Math.abs(entry - stop); int j = m.resistance(x.i, e); return j < 0 || !(r > 0) ? 99 : (m.s.h[j] - e) / r; }

    static PaperTrade trade(Plan p, Family.Setup u, Scene x, double entry, double stop, double target, Instant now, CommodityConfig k, LabConfig c, double margin, Quote4 q) {
        var s = x.spec; var t = new PaperTrade(); t.commodity = s.id(); t.name = s.name(); t.strategy = p.family().label; t.version = Plan.VERSION; t.configId = p.id(); t.family = p.family().id; t.side = p.side(); t.frame = p.frame(); t.quantity = "1 lot (" + s.lot() + ")"; t.perPoint = s.perPoint();
        t.signalAt = x.t.end(u.i()); t.signalOrigin = u.origin(); t.openedAt = now; t.checkedTo = now; t.signalPrice = u.price(); t.entry = t.last = t.best = entry; t.initialStop = t.stop = stop; t.target = target; t.risk = p.side() * (entry - stop); t.riskInr = Risk.loss(s, k, p.side(), entry, stop); t.plannedCosts = Risk.directionalCosts(s, k, p.side(), entry, target);
        t.breakEvenAt = p.breakEvenR(); t.trail = p.trail(); t.exitRule = p.exit().equals("none") ? null : p.exit(); t.holdMinutes = p.holdMinutes(); t.regime = x.regime.name(); t.event = x.event; t.daysToExpiry = x.daysToExpiry; t.marginInr = margin; t.atr = x.t.s.atr[x.i]; t.why = u.why(); Double g = x.flow == null ? null : x.flow.of(p.side()).agree(); t.flowAgreed = g == null ? null : g > 0; t.facts = facts(p, x, entry, stop, target, k, q);
        // Extra research fact, deliberately not added to the fixed ML feature vector/schema.
        if (x.i >= k.buildupBars && t.atr > 0) {
            int from=x.i-k.buildupBars;
            t.facts.put("directionalPriceMoveAtr",p.side()*(x.t.s.c[x.i]-x.t.s.c[from])/t.atr);
            if(x.t.s.oi[from]>0&&x.t.s.oi[x.i]>0)t.facts.put("directionalOiChangePct",(x.t.s.oi[x.i]/x.t.s.oi[from]-1)*100);
        }
        return t;
    }
    /** What the order saw, for the facts; null on past prices. */
    record Quote4(double spreadPct, double depthLots) { }

    /** The order is part of the schema: never change it, make a new schema. */
    static final String SCHEMA = "commodity-features-v1";
    static final List<String> FEATURES = List.of("emaSlope", "ema20Distance", "ema50Distance", "atrPercentile", "atrPct", "adx", "rsi", "vwapDistance", "volume", "crosses", "biggerTrend", "oiChange", "flow1m", "flow5m", "flowKnown", "book", "spreadPct", "depthLots", "trendWith", "trendAgainst", "sideways", "jumpy", "minuteOfDay", "daysToExpiry", "nearReport", "netRR", "stopAtr", "roomR", "side", "isGas", "isGold", "isZinc");
    static Map<String, Double> facts(Plan p, Scene x, double entry, double stop, double target, CommodityConfig k, Quote4 q) {
        var f = new LinkedHashMap<String, Double>(); int side = p.side(), i = x.i; var m = x.t.of(side); double a = m.s.atr[i], c = m.s.c[i], loss = Risk.loss(x.spec, k, side, entry, stop); var g = x.flow == null ? null : x.flow.of(side); var r = side > 0 ? x.regime : x.regime.mirror(); var at = x.t.end(i).atZone(MarketHours.IST);
        f.put("emaSlope", m.slope[i]); f.put("ema20Distance", (c - m.e20[i]) / a); f.put("ema50Distance", (c - m.e50[i]) / a); f.put("atrPercentile", m.atrPct[i]); f.put("atrPct", a / Math.abs(c) * 100); f.put("adx", m.adx[i]); f.put("rsi", m.s.rsi[i]); f.put("vwapDistance", (c - m.vwap[i]) / a); f.put("volume", m.s.volumeRatio(i)); f.put("crosses", (double) x.t.crosses[i]); f.put("biggerTrend", x.up == null ? Double.NaN : (double) side * x.up.trend(x.t.end(i)));
        f.put("oiChange", i >= 6 && m.s.oi[i - 6] > 0 && m.s.oi[i] > 0 ? (m.s.oi[i] / m.s.oi[i - 6] - 1) * 100 : Double.NaN); f.put("flow1m", g == null || g.d(60) == null ? Double.NaN : g.d(60)); f.put("flow5m", g == null || g.d(300) == null ? Double.NaN : g.d(300)); f.put("flowKnown", g == null || g.known() == null ? Double.NaN : g.known()); f.put("book", g == null || g.book() == null ? Double.NaN : g.book()); f.put("spreadPct", q == null ? Double.NaN : q.spreadPct); f.put("depthLots", q == null ? Double.NaN : q.depthLots);
        f.put("trendWith", r == Regime.TREND_UP ? 1.0 : 0); f.put("trendAgainst", r == Regime.TREND_DOWN ? 1.0 : 0); f.put("sideways", r == Regime.SIDEWAYS ? 1.0 : 0); f.put("jumpy", r == Regime.HIGH_VOLATILITY ? 1.0 : 0); f.put("minuteOfDay", (double) at.getHour() * 60 + at.getMinute()); f.put("daysToExpiry", x.daysToExpiry == null ? Double.NaN : (double) x.daysToExpiry); f.put("nearReport", x.event == null || x.event.equals("NONE") ? 0.0 : x.event.equals("BEFORE") ? 1.0 : 2.0);
        f.put("netRR", (Math.abs(target - entry) * x.spec.perPoint() - Risk.directionalCosts(x.spec, k, side, entry, target)) / loss); f.put("stopAtr", Math.abs(entry - stop) / a); f.put("roomR", Math.min(10, room(x, side, entry, stop))); f.put("side", (double) side); f.put("isGas", x.spec.id().equals("NATGAS") ? 1.0 : 0); f.put("isGold", x.spec.id().equals("GOLD") ? 1.0 : 0); f.put("isZinc", x.spec.id().equals("ZINC") ? 1.0 : 0);
        f.replaceAll((n, v) -> v == null || !Double.isFinite(v) ? null : Math.round(v * 1e4) / 1e4); return f;
    }

    /** Where this moment stands against the weekly report: NONE, BEFORE (up to 2 hours), DURING (the pause around it) or AFTER (up to 3 hours). */
    static String event(CommoditySpec s, InventoryCalendar cal, Instant t, CommodityConfig k) {
        if (s.inventory().isEmpty()) return "NONE"; long to = Duration.between(t, cal.next(s.inventory(), t)).toMinutes(), from = Duration.between(cal.last(s.inventory(), t), t).toMinutes();
        return to <= k.inventoryBefore || from < k.inventoryAfter ? "DURING" : to <= 120 ? "BEFORE" : from <= 180 ? "AFTER" : "NONE";
    }
    /** Trades are closed five minutes before a report comes out: a stop does not protect against a jump. */
    static Instant reportExit(CommoditySpec s, InventoryCalendar cal, Instant opened) { return s.inventory().isEmpty() ? null : cal.next(s.inventory(), opened).minusSeconds(300); }
}
