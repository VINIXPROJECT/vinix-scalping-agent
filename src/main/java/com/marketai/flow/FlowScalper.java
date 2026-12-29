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

    public static final int MIN_SIGNS = 4, NEEDED = 20, SIGNS = 5;
    /** How many standard errors the two averages must be apart. */
    static final double CLEAR = 1.5;

    /** Null when order flow agrees with the trade, otherwise why it is left out. Unknown flow is never a yes. */
    public static String blocker(FlowSigns.Flow f, boolean put) {
        if (f == null || f.n() < MIN_SIGNS) return "order flow is not known well enough";
        int with = put ? f.down() : f.up();
        return with >= MIN_SIGNS ? null : "only " + with + " of " + f.n() + " signs agree";
    }

    /** Group correlated signs; a group with conflicting votes is neutral. */
    public static int groups(FlowSigns.Flow f, boolean put) {
        if (f == null) return 0;
        int[] votes = new int[3];
        for (var sign : f.signs()) {
            int i = switch (sign.name()) { case "average price", "busiest price" -> 0; case "buyers", "buying balance" -> 1; case "waiting orders" -> 2; default -> -1; };
            if (i >= 0) votes[i] += sign.dir() * (put ? -1 : 1);
        }
        return (int) Arrays.stream(votes).filter(v -> v > 0).count();
    }
    public static String entryBlocker(FlowBoard.EntryFlow evidence, boolean put) {
        if (evidence == null) return "NO_FLOW";
        if (evidence.problem() != null) return evidence.problem();
        String reason = blocker(evidence.flow(), put);
        if (reason != null) return reason;
        return groups(evidence.flow(), put) < 2 ? "INSUFFICIENT_FLOW_GROUPS" : null;
    }
    /**
     * The second rule on trial, on paper only and never used to authorize an order: three of the five signs instead of four, but then the last minute's buying balance must point the trade's way, the
     * last five minutes must not point against it, at most one sign may disagree, and the signs must come from two different kinds of evidence. Null = passes. Missing data is always a no.
     */
    public static String threeBlocker(FlowBoard.EntryFlow e, boolean put) {
        if (e == null) return "NO_FLOW"; if (e.problem() != null) return e.problem(); if (e.flow() == null) return "NO_FLOW"; int with = put ? e.flow().down() : e.flow().up(), against = put ? e.flow().up() : e.flow().down(), d = put ? -1 : 1;
        if (with < 3) return "only " + with + " of " + e.flow().n() + " signs agree"; if (against > 1) return against + " signs disagree"; if (e.recentDelta() == null) return "DELTA_UNKNOWN"; if (!(e.recentDelta() * d > .1)) return "DELTA_NOT_CONFIRMING";
        if (e.delta5() != null && e.delta5() * d < -.1) return "DELTA_5M_AGAINST"; return groups(e.flow(), put) < 2 ? "INSUFFICIENT_FLOW_GROUPS" : null;
    }
    public static boolean three(FlowBoard.EntryFlow e, boolean put) { return threeBlocker(e, put) == null; }
    /** Trouble with the data that can be over in a moment, so the same signal may be asked again while it is still valid. Signs that disagree are an answer, not trouble. */
    public static boolean temporary(String problem) {
        return problem != null && Set.of("NO_FLOW", "NO_FEED", "NO_FUTURE", "STALE_FEED", "QUIET_FEED", "LINE_DOWN", "RECOVERING", "STALE_TRADES", "STALE_FUTURE", "QUIET_FUTURE", "STALE_BOOK", "WARMING_UP", "LOW_RECENT_VOLUME", "FEW_SAMPLES", "LOW_CLASSIFICATION", "NO_FUTURE_CANDLES", "STALE_FUTURE_CANDLES", "MISSING_CANDLES", "INSUFFICIENT_DATA", "DELTA_UNKNOWN", "DELTA_5M_UNKNOWN", "NO_DEPTH", "STALE_DEPTH", "DEPTH_TIME_MISMATCH", "TRADE_TIME_MISMATCH", "DEPTH_PRICE_MISMATCH", "NO_OPTION_PRICE", "CHECKS_TOO_SLOW").contains(problem);
    }
    public static double netRewardRisk(com.marketai.strategy.TradePlanner.Plan p) {
        if (p.quantity() <= 0 || !(p.premiumStop() < p.entry() && p.entry() < p.premiumTarget())) return Double.NaN;
        var cost = com.marketai.audit.CostModel.forKey(p.optionKey());
        double reward = (p.premiumTarget()-p.entry())*p.quantity()-cost.roundTrip(p.entry(),p.premiumTarget(),p.quantity());
        double risk = (p.entry()-p.premiumStop())*p.quantity()+cost.roundTrip(p.entry(),p.premiumStop(),p.quantity());
        return reward/risk;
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
        m.put("perTradeInr", l.isEmpty() ? null : net / l.size()); m.put("perTradeR", l.isEmpty() ? null : r / l.size());
        double gains=0, losses=0, equity=0, peak=0, drawdown=0, minutes=0; int timed=0;
        for(var t:l.stream().sorted(Comparator.comparing(x -> x.closed, Comparator.nullsLast(Comparator.naturalOrder()))).toList()) {
            double x=ShadowTracker.netInr(t); gains+=Math.max(0,x); losses+=Math.max(0,-x); equity+=x; peak=Math.max(peak,equity); drawdown=Math.max(drawdown,peak-equity);
            if(t.closed!=null&&t.created!=null){minutes+=java.time.Duration.between(t.created,t.closed).toSeconds()/60.0;timed++;}
        }
        m.put("profitFactor",losses>0?gains/losses:null);m.put("maxDrawdownInr",l.isEmpty()?null:drawdown);m.put("winPct",l.isEmpty()?null:100.0*won/l.size());m.put("holdingMinutes",timed==0?null:minutes/timed);return m;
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
        var m = new LinkedHashMap<String, Object>(); m.put("since", from == null ? null : from.toString()); m.put("needed", NEEDED); m.put("overBudget", aside); m.put("normal", side(normal)); m.put("flow", side(flow)); m.put("verdict", "RESEARCH_ONLY"); m.put("comparisonMethod", "Unpaired descriptive results; not evidence of superiority");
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
