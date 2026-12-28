package com.marketai.signal;

import com.marketai.ai.AiTrader;
import com.marketai.audit.Candles;
import com.marketai.strategy.ShadowTracker;

import java.util.*;

/**
 * May the normal scalper start to use the EMA and VWAP signals? Two proofs are asked for each test rule (its own finished paper trades and the test on past prices), and one paired
 * comparison: the normal scalper's own trades, all of them against only those where EMA and VWAP pointed the same way. It answers and shows; it switches nothing on. Pure.
 */
public final class LabGate {
    private LabGate() {}

    static final int TRADES = 30, DAYS = 10, KEPT = 15; static final double PROFIT_FACTOR = 1.2, SURE = 1.28; // 1.28 standard errors: about 9 in 10

    /** mean, its standard error, profit factor (null = no loss yet). */
    record Stats(int n, long days, double mean, double error, Double profitFactor) {}
    static Stats stats(List<ShadowTracker.Shadow> l) {
        double sum = 0, win = 0, loss = 0; for (var s : l) { double r = ShadowTracker.netR(s); sum += r; if (r > 0) win += r; else loss -= r; }
        double mean = l.isEmpty() ? 0 : sum / l.size(), v = 0; for (var s : l) v += Math.pow(ShadowTracker.netR(s) - mean, 2);
        return new Stats(l.size(), l.stream().map(s -> Candles.day(s.created)).distinct().count(), mean, l.size() > 1 ? Math.sqrt(v / (l.size() - 1) / l.size()) : Double.NaN, loss > 0 ? win / loss : null);
    }
    static boolean counts(ShadowTracker.Shadow s, String strategy, String version) {
        return strategy.equals(s.strategy) && version.equals(s.version) && s.created != null && !ShadowTracker.overBudget(s) && ShadowTracker.netInr(s) != null;
    }
    private static Map<String, Object> check(String what, boolean ok, String now) { var m = new LinkedHashMap<String, Object>(); m.put("what", what); m.put("ok", ok); m.put("now", now); return m; }
    private static String r(double v) { return String.format(Locale.ROOT, "%+.2f of the risk", v); }

    /** history: the rows of the test on past prices ({@link LabBacktest}), empty when it was not run. */
    public static Map<String, Object> rule(String name, String kind, String strategy, String version, List<ShadowTracker.Shadow> closed, List<Map<String, Object>> history) {
        var s = stats(closed.stream().filter(x -> counts(x, strategy, version)).toList()); var past = history.stream().filter(m -> kind.equals(m.get("rule"))).toList(); long good = past.stream().filter(m -> "POSITIVE".equals(m.get("verdict")) && m.get("laterR") instanceof Double d && d > 0).count();
        var checks = List.of(check(TRADES + " finished paper trades", s.n() >= TRADES, String.valueOf(s.n())), check("On at least " + DAYS + " days", s.days() >= DAYS, String.valueOf(s.days())),
                check("Clearly above zero after charges", s.n() >= TRADES && s.mean() - SURE * s.error() > 0, s.n() == 0 ? "no result yet" : r(s.mean()) + " per trade"),
                check("Profit factor of " + PROFIT_FACTOR + " or more", s.n() >= TRADES && (s.profitFactor() == null || s.profitFactor() >= PROFIT_FACTOR), s.profitFactor() == null ? "not known" : String.format(Locale.ROOT, "%.2f", s.profitFactor())),
                check("Makes money on past prices, also in the later part", !past.isEmpty() && good * 3 >= past.size() * 2L, past.isEmpty() ? "test not run since the app started" : good + " of " + past.size() + " indices"));
        var m = new LinkedHashMap<String, Object>(); m.put("name", name); m.put("version", version); m.put("checks", checks); m.put("passed", checks.stream().allMatch(c -> (Boolean) c.get("ok"))); return m;
    }

    /** Would EMA and VWAP have kept this trade? Null when it was not known at the entry. */
    static Boolean kept(ShadowTracker.Shadow s) {
        Double v = s.facts == null ? null : s.facts.get("ctxVwap"), e = s.facts == null ? null : s.facts.get("ctxEma"); return v == null || e == null ? null : v > 0 && e >= 0.6;
    }
    /** The same trades with and without the extra condition: nothing else differs between the two sides. */
    public static Map<String, Object> paired(List<ShadowTracker.Shadow> closed, String version) {
        var all = closed.stream().filter(x -> counts(x, AiTrader.SCALP, version) && kept(x) != null).toList(); var in = all.stream().filter(LabGate::kept).toList(); var out = all.stream().filter(x -> !kept(x)).toList(); Stats a = stats(all), k = stats(in), d = stats(out);
        boolean enough = all.size() >= TRADES && in.size() >= KEPT && out.size() >= 5; double error = Math.sqrt(k.error() * k.error() + d.error() * d.error());
        String verdict = !enough ? "EARLY" : Math.abs(k.mean() - d.mean()) < SURE * error || Double.isNaN(error) ? "UNCLEAR" : k.mean() > d.mean() && k.mean() > 0 ? "BETTER" : k.mean() > d.mean() ? "STILL_LOSING" : "WORSE";
        var m = new LinkedHashMap<String, Object>(); m.put("trades", a.n()); m.put("meanR", a.n() == 0 ? null : a.mean()); m.put("kept", k.n()); m.put("keptR", k.n() == 0 ? null : k.mean()); m.put("dropped", d.n()); m.put("droppedR", d.n() == 0 ? null : d.mean()); m.put("needed", TRADES); m.put("verdict", verdict); return m;
    }
}
