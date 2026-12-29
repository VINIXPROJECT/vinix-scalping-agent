package com.marketai.strategy;

import java.util.*;

/**
 * Exit rules on trial, followed on paper on the very same purchases: when to move the stop to breakeven, when to start trailing and how far behind. Breakeven here means after charges, the gap
 * between bid and ask, and slippage. Targets, stops and times are those of the trade itself, so only the trailing differs. Nothing here reaches a real position. Pure, apart from what
 * ShadowTracker writes down.
 */
public final class ExitTrials {
    private ExitTrials() {}

    /** at = 0.7 means: once price was 0.7 of the first risk in front. net = breakeven after costs instead of the plain entry price. */
    public record Policy(String id, double breakevenAt, double trailAt, double gap, boolean net) {
        public String label() { return "exit-v1".equals(id) ? "Present rule: breakeven at 1, trail from 1.5, 0.5 behind" : String.format(Locale.ROOT, "Breakeven at %.1f, trail from %.1f, %.1f behind", breakevenAt, trailAt, gap); }
    }
    /** The rule the Executioner has, unchanged. */
    public static final Policy BASE = new Policy("exit-v1", ExitPolicy.BREAKEVEN_AT_R, ExitPolicy.TRAIL_AT_R, ExitPolicy.TRAIL_GAP_R, false);
    public static final List<Policy> ALL;
    static {
        var l = new ArrayList<Policy>(); l.add(BASE);
        for (double b : new double[]{.7, .8, 1}) for (double t : new double[]{1.1, 1.2, 1.5}) for (double g : new double[]{.3, .4}) l.add(new Policy(String.format(Locale.ROOT, "exit-b%.0f-t%.0f-g%.0f", b * 10, t * 10, g * 10), b, t, g, true));
        ALL = List.copyOf(l);
    }
    /** Percent of the premium lost to slippage on each side, as in the safety check (audit.slippage-bps 5). */
    static final double SLIP = 0.0005;

    /** How far the index must move for the option to pay back charges, the gap between bid and ask, and slippage. NaN when that cannot be known. */
    public static double breakevenMove(double entry, int quantity, double spread, double delta, String optionKey) {
        double d = Math.abs(delta); if (!(entry > 0) || quantity <= 0 || !(d > 0) || !(spread >= 0)) return Double.NaN;
        double cost = com.marketai.audit.CostModel.forKey(optionKey).roundTrip(entry, entry, quantity) / quantity + 2 * SLIP * entry + spread;
        cost = com.marketai.audit.CostModel.forKey(optionKey).roundTrip(entry, entry + cost, quantity) / quantity + 2 * SLIP * entry + spread; // the tax on selling grows with the price
        return cost / d;
    }

    /** The stop for the best price so far. It depends on that price only, and the best price never gets worse, so the stop can only move the trade's way. Pure. */
    public static double stop(Policy p, boolean up, double entry, double initialStop, double best, double breakevenMove) {
        double risk = Math.abs(entry - initialStop); if (!(risk > 0) || !Double.isFinite(best)) return initialStop;
        int s = up ? 1 : -1; double gain = s * (best - entry), at = Double.NEGATIVE_INFINITY;
        if (gain >= p.breakevenAt() * risk) { double move = p.net() ? breakevenMove : 0; if (Double.isFinite(move) && gain >= move + .1 * risk) at = move; } // costs above the gain: no breakeven stop, it would sell at a loss at once
        if (gain >= p.trailAt() * risk) at = Math.max(at, gain - p.gap() * risk);
        double stop = entry + s * at; return !Double.isFinite(stop) ? initialStop : up ? Math.max(initialStop, stop) : Math.min(initialStop, stop);
    }

    /** What the trade made after charges, in units of the option risk, had this rule closed it. Null = not known. */
    public static Double result(ShadowTracker.Shadow s, Policy p) {
        if (!ShadowTracker.trainable(s) || !s.exitTrials) return null;
        return s.exits != null && s.exits.containsKey(p.id()) ? s.exits.get(p.id()) : Double.valueOf(ShadowTracker.netR(s)); // never stopped earlier: the same end as without it
    }

    /** Best and worst moment of the index in units of the first risk, what was given back from the best moment, and which part of it was kept. */
    public record Excursion(double mfe, double mae, double giveback, Double efficiency) {}
    public static Excursion excursion(ShadowTracker.Shadow s) {
        double risk = Math.abs(s.underlyingEntry - s.underlyingStop); if (!(risk > 0) || s.bestUnderlying == 0 || s.worstUnderlying == 0) return null; int d = "CE".equals(s.direction) ? 1 : -1;
        double mfe = Math.max(0, d * (s.bestUnderlying - s.underlyingEntry) / risk), mae = Math.max(0, d * (s.underlyingEntry - s.worstUnderlying) / risk); return new Excursion(mfe, mae, Math.max(0, mfe - s.r), mfe > .05 ? s.r / mfe : null);
    }

    static final int NEEDED = 50, LATER = 20, LATER_DAYS = 5, DAYS = 10;
    /** Gain of one list of results over another on the later trades only: at least LATER trades on LATER_DAYS days, at least MIN_GAIN_R a trade, and clearly above chance (1.64 standard errors). Pure. */
    static boolean holdsLater(List<Double> gains, long days) {
        int n = gains.size(); if (n < LATER || days < LATER_DAYS) return false; double m = gains.stream().mapToDouble(x -> x).average().orElse(0), v = 0; for (double g : gains) v += (g - m) * (g - m); double se = Math.sqrt(v / (n - 1) / n);
        return m >= ExitPolicy.MIN_GAIN_R && m - 1.64 * se > 0;
    }
    private static Map<String, Object> line(String id, String name, List<Double> r, List<Double> plain) {
        double sum = 0, up = 0, down = 0, eq = 0, top = 0, dd = 0, gain = 0; int won = 0; for (int i = 0; i < r.size(); i++) { double x = r.get(i); sum += x; if (x > 0) { won++; up += x; } else down -= x; eq += x; top = Math.max(top, eq); dd = Math.max(dd, top - eq); gain += x - plain.get(i); }
        var m = new LinkedHashMap<String, Object>(); int n = r.size(); m.put("id", id); m.put("name", name); m.put("trades", n); m.put("won", won); m.put("meanR", n == 0 ? null : sum / n); m.put("profitFactor", down > 0 ? up / down : null); m.put("drawdownR", dd); m.put("gainR", n == 0 ? null : gain / n); m.put("preliminary", n >= ExitPolicy.MIN_TRADES && gain / n >= ExitPolicy.MIN_GAIN_R); return m;
    }
    /** Every rule on the same trades. The best one is chosen on the first 60% and then looked at once on the later 40%: with nineteen rules the best of all would look good by luck. */
    public static Map<String, Object> report(List<ShadowTracker.Shadow> closed) {
        var rows = closed.stream().filter(s -> s.exitTrials && ShadowTracker.trainable(s) && ALL.stream().allMatch(p -> result(s, p) != null)).sorted(Comparator.comparing((ShadowTracker.Shadow s) -> s.created)).toList(); var plain = rows.stream().map(ShadowTracker::netR).toList(); var out = new ArrayList<Map<String, Object>>(); out.add(line("none", "No trailing", plain, plain)); var by = new LinkedHashMap<Policy, List<Double>>();
        for (var p : ALL) { var r = rows.stream().map(s -> result(s, p)).toList(); by.put(p, r); out.add(line(p.id(), p.label(), r, plain)); }
        var m = new LinkedHashMap<String, Object>(); int cut = (int) Math.floor(rows.size() * .6); long days = rows.stream().map(s -> com.marketai.audit.Candles.day(s.created)).distinct().count(); m.put("trades", rows.size()); m.put("days", days); m.put("needed", NEEDED); m.put("neededDays", DAYS); m.put("rows", out);
        if (rows.size() >= NEEDED && days >= DAYS) {
            Policy best = null; double top = Double.NEGATIVE_INFINITY; for (var e : by.entrySet()) if (e.getKey() != BASE) { double v = 0; for (int i = 0; i < cut; i++) v += e.getValue().get(i); if (v > top) { top = v; best = e.getKey(); } }
            var gains = new ArrayList<Double>(); var base = by.get(BASE); var rival = sum(plain, cut) >= sum(base, cut) ? plain : base; var pick = by.get(best); for (int i = cut; i < rows.size(); i++) gains.add(pick.get(i) - rival.get(i));
            long later = rows.subList(cut, rows.size()).stream().map(s -> com.marketai.audit.Candles.day(s.created)).distinct().count(); m.put("best", best.id()); m.put("bestName", best.label()); m.put("laterTrades", gains.size()); m.put("laterGainR", gains.stream().mapToDouble(x -> x).average().orElse(0)); m.put("holds", holdsLater(gains, later));
        }
        double mfe = 0, mae = 0, back = 0, eff = 0; int n = 0, k = 0; for (var s : closed) if (s.exitTrials && ShadowTracker.trainable(s)) { var x = excursion(s); if (x == null) continue; n++; mfe += x.mfe(); mae += x.mae(); back += x.giveback(); if (x.efficiency() != null) { k++; eff += x.efficiency(); } }
        m.put("excursion", n == 0 ? null : Map.of("trades", n, "mfeR", mfe / n, "maeR", mae / n, "givebackR", back / n, "kept", k == 0 ? 0 : eff / k)); return m;
    }
    private static double sum(List<Double> l, int n) { double s = 0; for (int i = 0; i < n; i++) s += l.get(i); return s; }
}
