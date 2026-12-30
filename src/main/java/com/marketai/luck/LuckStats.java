package com.marketai.luck;

import java.util.*;
import java.util.function.Function;

/** Results in numbers, always after charges. Pure. */
public record LuckStats(String name, int trades, int won, double netInr, double grossInr, double costsInr, double slippageInr, Double perTradeInr, Double profitFactor, double drawdownInr, Double after1, Double after5, Double seconds) {
    static LuckStats of(String name, List<LuckTrade> all) {
        var l = all.stream().filter(LuckTrade::counted).sorted(Comparator.comparing(t -> t.closedAt)).toList(); double net = 0, gross = 0, cost = 0, slip = 0, plus = 0, minus = 0, top = 0, fall = 0, sec = 0; int won = 0;
        for (var t : l) { net += t.netInr; gross += t.grossInr; cost += t.costsInr; slip += t.slippageInr; if (t.netInr > 0) { won++; plus += t.netInr; } else minus -= t.netInr; top = Math.max(top, net); fall = Math.max(fall, top - net); sec += java.time.Duration.between(t.openedAt, t.closedAt).toMillis() / 1000.0; }
        int n = l.size(); return new LuckStats(name, n, won, net, gross, cost, slip, n == 0 ? null : net / n, minus > 0 ? plus / minus : null, fall, mean(l, t -> t.after1), mean(l, t -> t.after5), n == 0 ? null : sec / n);
    }
    static <T> Double mean(List<T> l, Function<T, Double> f) { var v = l.stream().map(f).filter(Objects::nonNull).toList(); return v.isEmpty() ? null : v.stream().mapToDouble(x -> x).average().orElse(0); }
    static List<LuckStats> by(List<LuckTrade> l, Function<LuckTrade, String> f) { var m = new TreeMap<String, List<LuckTrade>>(); for (var t : l) if (t.counted()) m.computeIfAbsent(String.valueOf(f.apply(t)), x -> new ArrayList<>()).add(t); return m.entrySet().stream().map(e -> of(e.getKey(), e.getValue())).toList(); }

    /** What became of the signals: taken, or left out by which check, and what one lot would have made in a minute. after… in option points. */
    public record Group(String name, int signals, int followed, Double after1, Double after5, Double after60, Double net60, Double wonPct) { }
    static List<Group> signals(List<LuckSignal> all) {
        var m = new LinkedHashMap<String, List<LuckSignal>>(); m.put("All signals", all); for (var s : all) m.computeIfAbsent("LEFT".equals(s.result) ? "Left out: " + s.reason : "NOT_FILLED".equals(s.result) ? "Order not filled" : "Bought", x -> new ArrayList<>()).add(s);
        return m.entrySet().stream().map(e -> { var l = e.getValue(); var done = l.stream().filter(s -> s.net60 != null).toList(); return new Group(e.getKey(), l.size(), done.size(), mean(l, s -> s.after1), mean(l, s -> s.after5), mean(l, s -> s.after60), mean(l, s -> s.net60), done.isEmpty() ? null : 100.0 * done.stream().filter(s -> s.net60 > 0).count() / done.size()); }).sorted(Comparator.comparingInt((Group g) -> g.name().equals("All signals") ? 0 : 1).thenComparingInt(g -> -g.signals())).toList();
    }

    /** One thing the record must show before Luck may be taken seriously. */
    public record Need(String what, String now, boolean ok) { }
    static List<Need> proof(List<LuckTrade> all, LuckConfig k) {
        var l = all.stream().filter(LuckTrade::counted).toList(); var s = of("", l); long days = l.stream().map(t -> com.marketai.audit.Candles.day(t.closedAt)).distinct().count(); var out = new ArrayList<Need>();
        out.add(new Need(k.needTrades + " finished trades", String.valueOf(l.size()), l.size() >= k.needTrades)); out.add(new Need(k.needDays + " trading days", String.valueOf(days), days >= k.needDays)); out.add(new Need("Money made per trade, after charges", s.perTradeInr() == null ? "No trade yet" : inr(s.perTradeInr()), s.perTradeInr() != null && s.perTradeInr() > 0));
        for (var kind : List.of("Trend", "Choppy")) { var x = of(kind, l.stream().filter(t -> kind.equals(t.market)).toList()); out.add(new Need("Also in a " + (kind.equals("Trend") ? "trending" : "choppy") + " market, over " + k.needEach + " trades", x.trades() + " trades" + (x.perTradeInr() == null ? "" : ", " + inr(x.perTradeInr()) + " each"), x.trades() >= k.needEach && x.perTradeInr() > 0)); }
        return out;
    }
    private static String inr(double v) { return (v < 0 ? "−₹" : "₹") + Math.round(Math.abs(v)); }
}
