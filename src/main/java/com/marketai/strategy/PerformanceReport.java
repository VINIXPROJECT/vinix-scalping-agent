package com.marketai.strategy;

import com.marketai.ai.AiTrader;
import com.marketai.audit.Candles;

import java.util.*;
import java.util.function.Function;

/**
 * What each strategy's paper record says: stop it, keep testing it, or wait for more trades, and what stands out in its losses. Plain counting by the app, no AI.
 * Results are net option rupees after charges, as live trading would have closed them; trades without a checked option price are left out.
 * It is advice for the owner. What may order by itself is decided by StrategyApproval and RuleGuard. Pure.
 */
public final class PerformanceReport {
    private PerformanceReport() {}

    public static final int MIN_TRADES = 20, ENOUGH = 50, MIN_GROUP = 8;

    private static double net(ShadowTracker.Shadow s) { return ShadowTracker.netInr(s); }
    /** The same result before charges. */
    static double gross(ShadowTracker.Shadow s) { return ((s.asTradedKnown ? s.asTradedExit : s.exitPremium) - s.entry) * s.quantity * s.riskScale; }
    private static double sum(List<ShadowTracker.Shadow> l) { return l.stream().mapToDouble(PerformanceReport::net).sum(); }
    private static String inr(double v) { return String.format(Locale.ROOT, "₹%,.0f", Math.abs(v)); }

    static String nameOf(ShadowTracker.Shadow s, String version) {
        if (AiTrader.SCALP.equals(s.strategy)) return !version.equals(s.version) ? "AI scalper, older versions" : "PE".equals(s.direction) ? "AI scalper, puts" : "AI scalper, calls";
        return s.strategy == null ? "Breakout option" : s.strategy;
    }

    public static List<Map<String, Object>> build(List<ShadowTracker.Shadow> closed, String scalperVersion) {
        var groups = new TreeMap<String, List<ShadowTracker.Shadow>>();
        for (var s : closed) if (s.sellKey == null && !AiTrader.SKIPPED.equals(s.strategy) && !ShadowTracker.isCrewCopy(s.strategy)) groups.computeIfAbsent(nameOf(s, scalperVersion), k -> new ArrayList<>()).add(s);
        var out = new ArrayList<Map<String, Object>>();
        groups.forEach((k, l) -> out.add(one(k, l)));
        var order = List.of("STOP", "WORKING", "KEEP", "MORE");
        out.sort(Comparator.comparingInt((Map<String, Object> m) -> order.indexOf((String) m.get("state"))).thenComparing(m -> -(Integer) m.get("priced")));
        return out;
    }

    static Map<String, Object> one(String name, List<ShadowTracker.Shadow> all) {
        var l = all.stream().filter(s -> ShadowTracker.netInr(s) != null).toList();
        int n = l.size();
        double net = sum(l), gross = l.stream().mapToDouble(PerformanceReport::gross).sum();
        double win = l.stream().mapToDouble(PerformanceReport::net).filter(v -> v > 0).sum(), loss = win - net;
        Double pf = loss > 0 ? win / loss : null;
        String state, why;
        if (n < MIN_TRADES) { state = "MORE"; why = n + " of " + MIN_TRADES + " trades with a checked price"; }
        else if (net < 0 && pf != null && pf < 0.8) { state = "STOP"; why = String.format(Locale.ROOT, "Won only ₹%.2f for every ₹1 lost over %d trades", pf, n); }
        else if (net < 0) { state = "KEEP"; why = "Losing a little; not clear yet"; }
        else if (n < ENOUGH) { state = "KEEP"; why = "In profit, but " + n + " of " + ENOUGH + " trades is a small sample"; }
        else if (pf == null || pf >= 1.3) { state = "WORKING"; why = pf == null ? "No losing trade yet" : String.format(Locale.ROOT, "Won ₹%.2f for every ₹1 lost over %d trades", pf, n); }
        else { state = "KEEP"; why = String.format(Locale.ROOT, "Thin profit: ₹%.2f won for every ₹1 lost", pf); }
        var m = new LinkedHashMap<String, Object>();
        m.put("name", name); m.put("state", state); m.put("why", why); m.put("trades", all.size()); m.put("priced", n);
        m.put("netInr", net); m.put("grossInr", gross); m.put("chargesInr", gross - net); m.put("profitFactor", pf);
        m.put("findings", findings(l, net, gross));
        return m;
    }

    /** What stands out. A group of fewer than MIN_GROUP trades is never mentioned. */
    static List<String> findings(List<ShadowTracker.Shadow> l, double net, double gross) {
        var out = new ArrayList<String>();
        if (l.size() < MIN_GROUP) return out;
        if (net < 0 && gross > 0) out.add("Charges turn a gain of " + inr(gross) + " into a loss of " + inr(net) + ".");
        else if (gross > 0 && gross - net > 0.4 * gross) out.add(String.format(Locale.ROOT, "Charges take %.0f%% of what it earns.", 100 * (gross - net) / gross));
        long rightButLost = l.stream().filter(s -> s.r > 0 && net(s) < 0).count();
        if (rightButLost >= 3 && rightButLost >= 0.2 * l.size()) out.add(rightButLost + " of " + l.size() + " trades were right about the index but still lost money on the option.");
        worst(l, s -> List.of(Candles.minuteOfDay(s.created) / 60)).ifPresent(e -> out.add(String.format(Locale.ROOT, "Weakest hour: %02d:00 to %02d:00, %d trades lost %s.", e.getKey(), e.getKey() + 1, e.getValue().size(), inr(sum(e.getValue())))));
        worst(l, s -> s.triggers == null ? List.<String>of() : s.triggers).ifPresent(e -> out.add("Weakest trigger: \"" + e.getKey() + "\", " + e.getValue().size() + " trades lost " + inr(sum(e.getValue())) + "."));
        if (l.stream().map(s -> s.underlyingSymbol).distinct().count() > 1)
            worst(l, s -> s.underlyingSymbol == null ? List.<String>of() : List.of(s.underlyingSymbol)).ifPresent(e -> out.add("Weakest on " + e.getKey() + ": " + e.getValue().size() + " trades lost " + inr(sum(e.getValue())) + "."));
        if (l.stream().map(s -> s.family).filter(Objects::nonNull).distinct().count() > 1)
            worst(l, s -> s.family == null ? List.<String>of() : List.of(ScalpFamily.rules(s.family).label())).ifPresent(e -> out.add("Weakest kind of trade: " + e.getKey().toLowerCase(Locale.ROOT) + ", " + e.getValue().size() + " trades lost " + inr(sum(e.getValue())) + "."));
        var ce = l.stream().filter(s -> "CE".equals(s.direction)).toList(); var pe = l.stream().filter(s -> "PE".equals(s.direction)).toList();
        if (ce.size() >= MIN_GROUP && pe.size() >= MIN_GROUP && (sum(ce) > 0) != (sum(pe) > 0))
            out.add(sum(ce) > 0 ? "Calls make money, puts lose it." : "Puts make money, calls lose it.");
        var stopped = l.stream().filter(s -> s.afterStopSeen).toList();
        long right = stopped.stream().filter(s -> s.rightAfterStop).count();
        if (stopped.size() >= MIN_GROUP && right >= 0.4 * stopped.size()) out.add("Stops may be too tight: " + right + " of " + stopped.size() + " stopped trades reached the target within 30 minutes afterwards.");
        var used = l.stream().filter(s -> net(s) > 0 && s.worstUnderlying != 0 && s.underlyingEntry != s.underlyingStop).mapToDouble(ShadowTracker::worstShare).sorted().toArray();
        if (used.length >= MIN_GROUP && used[(int) Math.ceil(used.length * 0.9) - 1] < 0.4) out.add("Stops may be wider than needed: nine in ten winning trades never used even 40% of the stop distance.");
        return out;
    }

    /** The group that lost the most, among groups of at least MIN_GROUP trades that lost money. A trade can be in more than one group. */
    private static <K extends Comparable<K>> Optional<Map.Entry<K, List<ShadowTracker.Shadow>>> worst(List<ShadowTracker.Shadow> l, Function<ShadowTracker.Shadow, List<K>> by) {
        var g = new TreeMap<K, List<ShadowTracker.Shadow>>();
        for (var s : l) for (K k : new LinkedHashSet<>(by.apply(s))) g.computeIfAbsent(k, x -> new ArrayList<>()).add(s);
        return g.entrySet().stream().filter(e -> e.getValue().size() >= MIN_GROUP && sum(e.getValue()) < 0).min(Comparator.comparingDouble(e -> sum(e.getValue())));
    }
}
