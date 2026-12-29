package com.marketai.signal;

import com.marketai.ai.AiTrader;
import com.marketai.strategy.ShadowTracker;

import java.util.*;

/** Results of the paper trades that began with an EMA cross: apart for every index, pair of averages and direction, and with and without order flow agreeing. Pure. */
public final class CrossStats {
    private CrossStats() {}
    static final int PROVEN = 30;

    /** "50/200|DOWN" for a setup named by EmaCross.Cross.name(); null for anything else. */
    public static String tag(String setup) {
        if (setup == null) return null; if (setup.equals("Golden Cross")) return "50/200|UP"; if (setup.equals("Death Cross")) return "50/200|DOWN";
        var m = java.util.regex.Pattern.compile("EMA (\\d+) crossed (above|below) EMA (\\d+)").matcher(setup); return m.find() ? m.group(1) + "/" + m.group(3) + "|" + (m.group(2).equals("above") ? "UP" : "DOWN") : null;
    }
    /** Only trades with a checked price, inside the limits, of the rule version that is in use now. */
    static boolean counts(ShadowTracker.Shadow s) {
        return s.crossTag != null && s.closed != null && !ShadowTracker.overBudget(s) && !s.borrowedPremium && ShadowTracker.netInr(s) != null
                && (AiTrader.LAB_CROSS.equals(s.strategy) && SignalDesk.CROSS_VERSION.equals(s.version) || AiTrader.LAB_EMA.equals(s.strategy) && SignalDesk.EMA_VERSION.equals(s.version));
    }
    private static Map<String, Object> sum(List<ShadowTracker.Shadow> l) {
        double r = 0, net = 0, win = 0, loss = 0; int won = 0; for (var s : l) { double v = ShadowTracker.netInr(s); r += ShadowTracker.netR(s); net += v; if (v > 0) { won++; win += v; } else loss -= v; }
        var m = new LinkedHashMap<String, Object>(); m.put("trades", l.size()); m.put("won", won); m.put("netInr", l.isEmpty() ? null : net); m.put("meanR", l.isEmpty() ? null : r / l.size()); m.put("profitFactor", loss > 0 ? win / loss : null); return m;
    }
    public static Map<String, Object> view(List<ShadowTracker.Shadow> closed) {
        var l = closed.stream().filter(CrossStats::counts).toList(); var by = new TreeMap<String, List<ShadowTracker.Shadow>>(); for (var s : l) by.computeIfAbsent(s.underlyingSymbol + "|" + s.crossTag, k -> new ArrayList<>()).add(s);
        var rows = new ArrayList<Map<String, Object>>();
        for (var e : by.entrySet()) { var p = e.getKey().split("\\|"); var m = new LinkedHashMap<String, Object>(); m.put("symbol", p[0]); m.put("pair", p[1]); m.put("up", p[2].equals("UP")); m.put("name", p[1].equals("50/200") ? p[2].equals("UP") ? "Golden Cross" : "Death Cross" : "EMA " + p[1].replace("/", " and ")); m.putAll(sum(e.getValue())); rows.add(m); }
        var big = l.stream().filter(s -> AiTrader.LAB_CROSS.equals(s.strategy)).toList(); var yes = big.stream().filter(s -> flow(s) != null && flow(s) > 0).toList(); var no = big.stream().filter(s -> flow(s) != null && flow(s) <= 0).toList();
        var flow = new LinkedHashMap<String, Object>(); flow.put("all", sum(big)); flow.put("agreed", sum(yes)); flow.put("against", sum(no)); flow.put("unknown", big.size() - yes.size() - no.size()); flow.put("needed", PROVEN); flow.put("early", yes.size() < PROVEN || no.size() < 5);
        var out = new LinkedHashMap<String, Object>(); out.put("rows", rows); out.put("flow", flow); return out;
    }
    static Double flow(ShadowTracker.Shadow s) { return s.facts == null ? null : s.facts.get("crossFlow"); }
}
