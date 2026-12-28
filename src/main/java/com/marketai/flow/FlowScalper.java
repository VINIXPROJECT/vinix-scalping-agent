package com.marketai.flow;

import com.marketai.ai.AiTrader;
import com.marketai.audit.Candles;
import com.marketai.strategy.ShadowTracker;

import java.time.Instant;
import java.util.*;

/**
 * The second paper scalper: the same setups, checks and exits as the free local scalper, with one extra rule: at least four of the five order-flow signs must point the trade's way.
 * It has its own trades and its own daily limit, so neither scalper holds the other one back. Paper only: nothing here can place an order. Pure.
 */
public final class FlowScalper {
    private FlowScalper() {}

    public static final int MIN_SIGNS = 4, NEEDED = 20;
    /** How many standard errors the two averages must be apart. */
    static final double CLEAR = 1.5;

    /** Null when order flow agrees with the trade, otherwise why it is left out. Unknown flow is never a yes. */
    public static String blocker(FlowSigns.Flow f, boolean put) {
        if (f == null || f.n() < MIN_SIGNS) return "order flow is not known well enough";
        int with = put ? f.down() : f.up();
        return with >= MIN_SIGNS ? null : "only " + with + " of " + f.n() + " signs agree";
    }

    public static boolean mine(ShadowTracker.Shadow s) { return AiTrader.FLOW_SCALP.equals(s.strategy); }

    /** Trades of the second scalper today on one index. */
    public static long today(List<ShadowTracker.Shadow> open, List<ShadowTracker.Shadow> closed, String key, Instant now) {
        var day = Candles.day(now); long n = 0;
        for (var l : List.of(open, closed)) for (var s : l) if (mine(s) && key.equals(s.underlyingKey) && s.created != null && Candles.day(s.created).equals(day)) n++;
        return n;
    }

    private static Map<String, Object> side(List<ShadowTracker.Shadow> l) {
        double net = 0, r = 0; int won = 0; for (var s : l) { double x = ShadowTracker.netInr(s); net += x; r += ShadowTracker.netR(s); if (x > 0) won++; }
        var m = new LinkedHashMap<String, Object>(); m.put("trades", l.size()); m.put("won", won); m.put("netInr", net);
        m.put("perTradeInr", l.isEmpty() ? null : net / l.size()); m.put("perTradeR", l.isEmpty() ? null : r / l.size()); return m;
    }

    /** Both scalpers over the same days: from the day of the second one's first trade, same rule version, finished trades with a checked option price only. */
    public static Map<String, Object> compare(List<ShadowTracker.Shadow> closed, List<ShadowTracker.Shadow> open, String version) {
        java.time.LocalDate from = null;
        for (var l : List.of(closed, open)) for (var s : l) if (mine(s) && version.equals(s.version) && s.created != null && (from == null || Candles.day(s.created).isBefore(from))) from = Candles.day(s.created);
        var normal = new ArrayList<ShadowTracker.Shadow>(); var flow = new ArrayList<ShadowTracker.Shadow>(); int aside = 0;
        for (var s : closed) {
            if (from == null || !version.equals(s.version) || s.created == null || Candles.day(s.created).isBefore(from) || ShadowTracker.netInr(s) == null) continue;
            if (ShadowTracker.overBudget(s)) { aside++; continue; } // one lot was above the risk limit: not a trade that could have been made
            if (mine(s)) flow.add(s); else if (AiTrader.SCALP.equals(s.strategy) || AiTrader.SCALP_BIG.equals(s.strategy)) normal.add(s);
        }
        var m = new LinkedHashMap<String, Object>(); m.put("since", from == null ? null : from.toString()); m.put("needed", NEEDED); m.put("overBudget", aside); m.put("normal", side(normal)); m.put("flow", side(flow)); m.put("verdict", verdict(normal, flow));
        m.put("open", open.stream().filter(FlowScalper::mine).map(s -> { var x = new LinkedHashMap<String, Object>(); x.put("symbol", s.symbol); x.put("created", s.created == null ? null : s.created.toString()); return x; }).toList());
        var last = closed.stream().filter(FlowScalper::mine).sorted(Comparator.comparing((ShadowTracker.Shadow s) -> s.closed).reversed()).limit(5).toList();
        m.put("recent", last.stream().map(s -> { var x = new LinkedHashMap<String, Object>(); x.put("symbol", s.symbol); x.put("closed", String.valueOf(s.closed)); x.put("outcome", s.outcome); x.put("netInr", ShadowTracker.netInr(s)); x.put("agree", s.facts == null ? null : s.facts.get("flowAgree")); return x; }).toList());
        return m;
    }

    /** EARLY until both have enough trades, then BETTER or WORSE only when the averages (in units of risk) are clearly apart. */
    static String verdict(List<ShadowTracker.Shadow> normal, List<ShadowTracker.Shadow> flow) {
        if (normal.size() < NEEDED || flow.size() < NEEDED) return "EARLY";
        double[] a = stats(normal), b = stats(flow); double error = Math.sqrt(a[1] / normal.size() + b[1] / flow.size()), diff = b[0] - a[0];
        return !(error > 0) || Math.abs(diff) < CLEAR * error ? "UNCLEAR" : diff > 0 ? "BETTER" : "WORSE";
    }
    private static double[] stats(List<ShadowTracker.Shadow> l) {
        double mean = l.stream().mapToDouble(ShadowTracker::netR).average().orElse(0), v = 0; for (var s : l) v += Math.pow(ShadowTracker.netR(s) - mean, 2);
        return new double[]{mean, l.size() > 1 ? v / (l.size() - 1) : 0};
    }
}
