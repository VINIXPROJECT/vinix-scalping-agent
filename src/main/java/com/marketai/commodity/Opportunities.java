package com.marketai.commodity;

import java.time.*;
import java.util.*;

/**
 * Lab results without the double counting. Many strategy accounts often take the same market moment; adding them up is research P&L, not what one account could have made.
 * An opportunity = the same commodity and contract, the same direction, signals within WINDOW of the first one (and, when both trades know it, the same setup origin within the window).
 * The portfolio simulation takes one trade per opportunity, chosen before its result is known: the first one opened, then the order of the plans. One position per commodity, at most maxOpen.
 * Pure: the same trades always give the same answer.
 */
final class Opportunities {
    static final Duration WINDOW = Duration.ofMinutes(15);
    private Opportunities() { }

    record Group(String key, String commodity, int side, Instant first, List<PaperTrade> trades) { }

    static Instant signal(PaperTrade t) { return t.signalAt != null ? t.signalAt : t.openedAt; }

    /** Groups in the order they started. */
    static List<Group> group(Collection<PaperTrade> all) {
        var l = all.stream().filter(t -> signal(t) != null && t.commodity != null).sorted(Comparator.comparing(Opportunities::signal).thenComparing(t -> String.valueOf(t.id))).toList();
        var out = new ArrayList<Group>(); var open = new HashMap<String, Group>();
        for (var t : l) {
            String base = t.commodity + "|" + t.contractKey + "|" + t.side; var g = open.get(base);
            boolean same = g != null && !signal(t).isAfter(g.first().plus(WINDOW)) && sameOrigin(g, t);
            if (!same) { g = new Group(base + "|" + signal(t), t.commodity, t.side, signal(t), new ArrayList<>()); open.put(base, g); out.add(g); }
            g.trades().add(t);
        }
        return out;
    }
    private static boolean sameOrigin(Group g, PaperTrade t) {
        if (t.signalOrigin == null) return true; for (var o : g.trades()) if (o.signalOrigin != null && Duration.between(o.signalOrigin, t.signalOrigin).abs().compareTo(WINDOW) > 0) return false; return true;
    }

    /** One trade per opportunity, picked without looking at results. order = the place of each plan id in the settings. */
    static List<PaperTrade> portfolio(List<Group> groups, Map<String, Integer> order, int maxOpen) {
        var picked = new ArrayList<PaperTrade>();
        for (var g : groups) {
            var t = g.trades().stream().filter(x -> x.openedAt != null).min(Comparator.comparing((PaperTrade x) -> x.openedAt).thenComparing(x -> order.getOrDefault(x.configId, Integer.MAX_VALUE)).thenComparing(x -> String.valueOf(x.id))).orElse(null);
            if (t == null) continue; var at = t.openedAt;
            long busy = picked.stream().filter(p -> p.openedAt.isBefore(at) && (p.closedAt == null || p.closedAt.isAfter(at))).count();
            boolean here = picked.stream().anyMatch(p -> p.commodity.equals(t.commodity) && p.openedAt.isBefore(at) && (p.closedAt == null || p.closedAt.isAfter(at)));
            if (!here && busy < maxOpen) picked.add(t);
        }
        return picked;
    }

    /** What the screen shows: executions against unique opportunities, and the one-trade-per-opportunity result. Only finished trades with a known result are added. */
    static Map<String, Object> summary(Collection<PaperTrade> all, Map<String, Integer> order, int maxOpen) {
        var groups = group(all); var pick = portfolio(groups, order, maxOpen); var done = pick.stream().filter(CommodityMl::counts).toList(); var m = new LinkedHashMap<String, Object>();
        m.put("label", "Research P&L adds up every strategy account. It is not a portfolio result.");
        m.put("executions", all.size()); m.put("opportunities", groups.size()); m.put("perOpportunity", groups.isEmpty() ? null : Math.round(10.0 * all.size() / groups.size()) / 10.0);
        m.put("portfolio", Metrics.of(done)); m.put("portfolioTrades", pick.size());
        m.put("quality", CommodityDesk.mapOf("verified", pick.stream().filter(t -> "VERIFIED".equals(t.exitQuality)).count(), "estimated", pick.stream().filter(t -> "ESTIMATED".equals(t.exitQuality)).count(), "unverified", pick.stream().filter(t -> !t.open() && !"VERIFIED".equals(t.exitQuality) && !"ESTIMATED".equals(t.exitQuality)).count(), "open", pick.stream().filter(PaperTrade::open).count()));
        m.put("rule", "One trade per opportunity: the first opened, then the order of the plans. Picked before the result is known. One position per commodity, at most " + maxOpen + " at a time.");
        return m;
    }

    /** Unique opportunities among trades that count for learning: the honest sample size. */
    static int effective(Collection<PaperTrade> counted) { return group(counted).size(); }

    /**
     * What each filter variant would have done to its baseline, matched trade by trade (the same commodity, direction and signal candle). Hypothetical: it uses the baseline's own results.
     * The variant's own paper account is shown next to it, as independent research. With fewer than 30 matched baseline trades, no conclusion is drawn.
     */
    static List<Map<String, Object>> filters(Collection<PaperTrade> counted, List<Plan> plans) {
        var out = new ArrayList<Map<String, Object>>(); var byPlan = new HashMap<String, List<PaperTrade>>(); for (var t : counted) if (t.configId != null) byPlan.computeIfAbsent(t.configId, x -> new ArrayList<>()).add(t);
        for (var p : plans) {
            if (!p.gated() || !p.id().contains("+")) continue; String base = p.id().substring(0, p.id().indexOf('+')); var b = byPlan.getOrDefault(base, List.of()); var v = byPlan.getOrDefault(p.id(), List.of());
            int kept = 0, dropped = 0, avoided = 0, missed = 0; double keptNet = 0, all = 0, avoidedInr = 0, missedInr = 0;
            for (var t : b) {
                boolean in = v.stream().anyMatch(x -> x.commodity.equals(t.commodity) && x.side == t.side && signal(x) != null && signal(t) != null && Duration.between(signal(x), signal(t)).abs().getSeconds() <= 60);
                all += t.netInr; if (in) { kept++; keptNet += t.netInr; } else { dropped++; if (t.netInr < 0) { avoided++; avoidedInr -= t.netInr; } else { missed++; missedInr += t.netInr; } }
            }
            int n = b.size(); Double base0 = n == 0 ? null : all / n, kept0 = kept == 0 ? null : keptNet / kept;
            out.add(CommodityDesk.mapOf("id", p.id(), "baseline", base, "baselineTrades", n, "kept", kept, "dropped", dropped, "lossesAvoided", avoided, "lossAvoidedInr", avoidedInr, "winsMissed", missed, "profitMissedInr", missedInr,
                    "baselinePerTrade", base0, "keptPerTrade", kept0, "incrementalPerTrade", base0 == null || kept0 == null ? null : kept0 - base0, "own", Metrics.of(v),
                    "verdict", n < 30 ? "Not enough evidence yet (" + n + " of 30 matched baseline trades)" : kept0 == null ? "It refused every baseline trade" : kept0 > base0 ? "Better per trade on the matched trades; not proven" : "Not better per trade on the matched trades"));
        }
        return out;
    }
}
