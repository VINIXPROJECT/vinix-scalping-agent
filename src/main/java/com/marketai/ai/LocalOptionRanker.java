package com.marketai.ai;

import com.marketai.strategy.ScalpFamily;

import java.util.*;

/**
 * One ranking for the option a local scalp buys: gap between bid and ask, delta, how much of the expected move the costs, time decay and gamma eat (costOfMovePct),
 * whether the quantity on offer covers the order, how expensive volatility is today, and days left. Refusals come first, then the score. Pure.
 */
public final class LocalOptionRanker {
    private LocalOptionRanker() {}

    public record Best(Map<?, ?> option, double score, String refusal) {}

    static final double MAX_SPREAD = 2, MIN_DELTA = 0.35, MAX_DELTA = 0.75, MAX_COST = 35, SPIKE_1M = 12;

    /** Why this option cannot be bought, or null. greeksKnown: at least one option of the list has them, so one without is suspicious. */
    static String refusal(Map<?, ?> c, boolean put, String family, boolean greeksKnown) { return refusal(c, put, family, greeksKnown, "oneLotFitsRisk", false); }
    /** fits: which limit one lot must be inside, the real one or the one for paper trades. */
    private static String refusal(Map<?, ?> c, boolean put, String family, boolean greeksKnown, String fits, boolean oldPremium) {
        double move = n(c, "premiumChangeLast5mPct"), now = n(c, "premiumChangeLast1mPct"), spread = n(c, "spreadPct"), delta = n(c, "delta"), cost = n(c, "costOfMovePct"), lot = n(c, "lot"), ask = n(c, "askQty");
        if (!(put ? "PE" : "CE").equals(c.get("type")) || !(c.get("id") instanceof String id) || !id.matches("c[1-9][0-9]*")) return "other side";
        if (!Boolean.TRUE.equals(c.get(fits))) return BIG;
        if (!(spread >= 0 && spread <= MAX_SPREAD)) return "the bid-ask gap is too wide";
        if (!(delta >= MIN_DELTA && delta <= MAX_DELTA)) return "it moves too little or too much with the index";
        if (!(cost >= 0 && cost < MAX_COST)) return "costs eat too much of the move";
        if (greeksKnown && Double.isNaN(n(c, "thetaPerMinute"))) return "its time decay is missing";
        if (lot > 0 && ask < lot) return "too few on offer for one lot";
        if (Boolean.TRUE.equals(c.get("spreadJumped"))) return "its bid-ask gap suddenly widened";
        if (now > SPIKE_1M) return "its price just jumped";
        if (oldPremium) { double least = ScalpFamily.rules(family).minPremiumPct(); return !(now > 0) || (least >= 0 ? !(move > least) : !(move >= least)) ? "its price does not confirm the move" : null; } // local-v3 asked every kind for a rise in the last minute
        String no = ScalpFamily.premium(family, move, now); return no == null ? null : no.substring(no.indexOf(':') + 2);
    }

    static double score(Map<?, ?> c, int minutes, Double ivPercentile, int daysLeft) {
        double spread = n(c, "spreadPct"), delta = n(c, "delta"), cost = n(c, "costOfMovePct"), move = n(c, "premiumChangeLast5mPct"), lot = n(c, "lot"), ask = n(c, "askQty"), theta = n(c, "thetaPerMinute"), premium = n(c, "premiumAsk");
        double s = 100 - 4 * spread - 40 * Math.abs(delta - 0.55) - cost + Math.max(-5, Math.min(5, move));
        if (lot > 0 && ask < 3 * lot) s -= 6 + 2 * spread;                              // thin: the order may pay more than the ask
        if (Double.isNaN(theta)) s -= 5; else if (premium > 0) s -= Math.min(15, 300 * theta * minutes / premium);
        if (ivPercentile != null && ivPercentile > 90) s -= 5;                           // options are dear today
        if (daysLeft <= 1) s -= 8;                                                       // decay and jumps grow near expiry
        return s;
    }

    /** An option that also fits the real limits always comes first; only without one is an option looked for that fits the limits for paper trades. */
    public static Best best(Map<String, Object> d, boolean put, String family, int minutes) { return best(d, put, family, minutes, LocalRules.NOW); }
    public static Best best(Map<String, Object> d, boolean put, String family, int minutes, LocalRules rules) {
        var real = best(d, put, family, minutes, "oneLotFitsRisk", rules.oldPremium()); if (real.option() != null) return real;
        var paper = best(d, put, family, minutes, "oneLotFitsPaper", rules.oldPremium()); return paper.option() != null || !BIG.equals(paper.refusal()) ? paper : real;
    }
    static final String BIG = "one lot is above the risk limit";
    private static Best best(Map<String, Object> d, boolean put, String family, int minutes, String fits, boolean oldPremium) {
        var all = LocalAgents.list(d.get("options"));
        boolean greeks = all.stream().anyMatch(o -> !Double.isNaN(n(LocalAgents.map(o), "thetaPerMinute")));
        double iv = LocalAgents.n(d, "ivPercentile"), days = LocalAgents.n(d, "daysToExpiry");
        Map<?, ?> best = null; double top = Double.NEGATIVE_INFINITY; String why = null;
        for (Object o : all) {
            var c = LocalAgents.map(o); String no = refusal(c, put, family, greeks, fits, oldPremium);
            if (no != null) { if (!"other side".equals(no) && why == null) why = no; continue; }
            double s = score(c, minutes, Double.isNaN(iv) ? null : iv, Double.isNaN(days) ? 9 : (int) days);
            if (s > top) { top = s; best = c; }
        }
        return best == null ? new Best(null, 0, why == null ? "no option on this side" : why) : new Best(best, top, null);
    }

    private static double n(Map<?, ?> m, String k) { return LocalAgents.n(m, k); }
}
