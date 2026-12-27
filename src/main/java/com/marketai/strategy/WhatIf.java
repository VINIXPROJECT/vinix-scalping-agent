package com.marketai.strategy;

import java.util.*;
import java.util.function.Predicate;

/**
 * Compares stricter settings on the trades already taken: which of them would still have been taken, and what those made. The settings in use are the loosest ones,
 * so every stricter one is a part of the same record and nothing has to be tried live. Only this version's trades with a checked option price. Pure.
 */
public final class WhatIf {
    private WhatIf() {}
    public static final int MIN_TRADES = 20;

    private static Predicate<ShadowTracker.Shadow> fact(String k, Predicate<Double> ok) { return s -> s.facts != null && s.facts.get(k) != null && ok.test(s.facts.get(k)); }

    public static Map<String, Object> build(List<ShadowTracker.Shadow> closed, String version) {
        var l = closed.stream().filter(s -> com.marketai.ai.AiTrader.SCALP.equals(s.strategy) && version.equals(s.version) && s.facts != null && ShadowTracker.netInr(s) != null).toList();
        var out = new LinkedHashMap<String, Object>();
        out.put("trades", l.size()); out.put("needed", MIN_TRADES);
        var rows = new ArrayList<Map<String, Object>>();
        if (l.size() >= MIN_TRADES) {
            row(rows, l, "All trades", "as now", s -> true);
            for (double v : new double[]{1.5, 2.0}) row(rows, l, "Target against risk", "at least " + v + " times", fact("rewardToRisk", x -> x >= v - 1e-9));
            for (double v : new double[]{3.0, 2.5, 2.0}) row(rows, l, "Distance from the average", "at most " + v + " candles", fact("extension", x -> x <= v));
            row(rows, l, "Option price, last 5 minutes", "not falling", fact("premium5m", x -> x >= 0)); row(rows, l, "Option price, last 5 minutes", "up 1% or more", fact("premium5m", x -> x >= 1));
            row(rows, l, "Way to the target", "no strong level in between", fact("clearPath", x -> x > 0));
            for (int v : new int[]{60, 80}) row(rows, l, "Order flow", v + "% of the signs on our side", fact("flowAgree", x -> x >= v / 100.0 - 1e-9));
            row(rows, l, "Heavy shares", "more with us than against us", fact("heavyAgree", x -> x > 0));
            row(rows, l, "Futures, last 5 minutes", "hurried buying or selling on our side", fact("futDelta5m", x -> x > 0));
            row(rows, l, "Buy or sell zone", "a good one right behind the entry", s -> s.facts.getOrDefault("zoneBehind", 99.0) <= 2 && s.facts.getOrDefault("zoneQuality", 0.0) >= 70);
            row(rows, l, "Buy or sell zone", "none close in the way", s -> s.facts.containsKey("flowAgree") && s.facts.getOrDefault("zoneAhead", 99.0) > 3);
            for (int v : new int[]{20, 15, 10}) row(rows, l, "Claude's answer", "within " + v + " seconds", fact("answerSeconds", x -> x <= v));
            for (int v : new int[]{60, 70, 80}) row(rows, l, "Claude's confidence", v + "% or more", s -> s.confidence != null && s.confidence >= v / 100.0 - 1e-9);
        }
        out.put("rows", rows);
        return out;
    }

    private static void row(List<Map<String, Object>> rows, List<ShadowTracker.Shadow> l, String setting, String value, Predicate<ShadowTracker.Shadow> keep) {
        var k = l.stream().filter(keep).toList(); double net = k.stream().mapToDouble(ShadowTracker::netInr).sum();
        var m = new LinkedHashMap<String, Object>();
        m.put("setting", setting); m.put("value", value); m.put("trades", k.size()); m.put("netInr", net); m.put("perTradeInr", k.isEmpty() ? null : net / k.size());
        rows.add(m);
    }
}
