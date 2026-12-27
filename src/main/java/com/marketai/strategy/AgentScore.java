package com.marketai.strategy;

import com.marketai.ai.AiTrader;

import java.util.*;

/**
 * Does an agent's advice help? Counted in rupees after charges, from paper trades with a checked option price:
 * <ul>
 * <li>Scout and Strategist: what the trades they wanted to skip made or lost. A skipped loss is money saved.</li>
 * <li>Hunter: the setup it put first against the setup that would have been first without it.</li>
 * <li>Exit watch: leaving when it said so against staying in the same trade to its normal end.</li>
 * </ul>
 * An agent helps (or costs money) only after MIN trades and only when the average is clearly away from zero. That is a first check, not proof.
 */
public final class AgentScore {
    private AgentScore() { }

    public static final String SCOUT = "Scout", STRATEGIST = "Strategist", HUNTER = "Hunter", EXIT_WATCH = "Exit watch";
    public static final List<String> AGENTS = List.of(SCOUT, STRATEGIST, HUNTER, EXIT_WATCH);
    public static final int MIN = 20;
    /** How many standard errors the average must be away from zero. */
    static final double CLEAR = 1.5;

    public enum State { LEARNING, HELPS, COSTS, UNCLEAR }

    /** withoutInr = the result without the advice, withInr = the result with it, helpInr = the difference. */
    public record Score(String agent, State state, int trades, double withoutInr, double withInr, double helpInr, String why) { }

    public static Score of(String agent, List<ShadowTracker.Shadow> closed) {
        double without = 0, with = 0;
        var help = new ArrayList<Double>();
        if (HUNTER.equals(agent)) {
            var passed = new HashMap<String, Double>();
            for (var s : closed) if (starts(s, AiTrader.CREW_PASSED_PREFIX) && s.pairId != null && ShadowTracker.netInr(s) != null) passed.put(s.pairId, ShadowTracker.netInr(s));
            for (var s : closed) {
                if (!starts(s, AiTrader.CREW_PICK_PREFIX) || s.pairId == null || !passed.containsKey(s.pairId)) continue;
                Double net = ShadowTracker.netInr(s);
                if (net == null) continue;
                without += passed.get(s.pairId); with += net; help.add(net - passed.get(s.pairId));
            }
        } else if (EXIT_WATCH.equals(agent)) {
            for (var s : closed) {
                Double net = ShadowTracker.netInr(s);
                if (s.exitAdvisedInr == null || net == null || ShadowTracker.isCrewCopy(s.strategy)) continue;
                without += net; with += s.exitAdvisedInr; help.add(s.exitAdvisedInr - net);
            }
        } else {
            for (var s : closed) {
                Double net = ShadowTracker.netInr(s);
                if (net == null || !starts(s, AiTrader.CREW_SKIP_PREFIX + agent + ":")) continue;
                without += net; help.add(-net);
            }
        }
        var state = judge(help);
        return new Score(agent, state, help.size(), without, with, with - without, why(state, help.size()));
    }

    public static List<Score> all(List<ShadowTracker.Shadow> closed) { return AGENTS.stream().map(a -> of(a, closed)).toList(); }

    /**
     * Claude against the local scalper on the same snapshots: both results in rupees, a side that did not trade counts 0. Pairs with a trade still open wait.
     */
    public static Map<String, Object> compare(List<ShadowTracker.Shadow> closed, List<ShadowTracker.Shadow> open) {
        var busy = new HashSet<String>(); for (var s : open) if (s.pairId != null) busy.add(s.pairId);
        var local = new HashMap<String, Double>(); var claude = new HashMap<String, Double>(); var skipped = new HashSet<String>();
        for (var s : closed) {
            Double net = ShadowTracker.netInr(s);
            if (s.pairId == null || net == null || busy.contains(s.pairId)) continue;
            if (AiTrader.COMPARE.equals(s.strategy)) claude.put(s.pairId, net);
            else if (AiTrader.SCALP.equals(s.strategy)) { local.put(s.pairId, net); if ("SKIP".equals(s.pairOther)) skipped.add(s.pairId); }
        }
        var pairs = new HashSet<>(claude.keySet()); pairs.addAll(skipped);
        double l = 0, c = 0; for (var p : pairs) { l += local.getOrDefault(p, 0.0); c += claude.getOrDefault(p, 0.0); }
        var m = new LinkedHashMap<String, Object>(); m.put("pairs", pairs.size()); m.put("localInr", l); m.put("claudeInr", c);
        return m;
    }

    /** Pure: the money each piece of advice saved (+) or cost (-). */
    static State judge(List<Double> help) {
        int n = help.size();
        if (n < MIN) return State.LEARNING;
        double mean = help.stream().mapToDouble(d -> d).average().orElse(0);
        double var = help.stream().mapToDouble(d -> (d - mean) * (d - mean)).sum() / (n - 1), margin = CLEAR * Math.sqrt(var / n);
        return mean > 0 && mean >= margin ? State.HELPS : mean < 0 && -mean >= margin ? State.COSTS : State.UNCLEAR;
    }

    private static String why(State s, int n) {
        return switch (s) {
            case LEARNING -> n + " of " + MIN + " finished trades";
            case HELPS -> "Its advice clearly saved or made money";
            case COSTS -> "Its advice clearly cost money: consider switching it off";
            case UNCLEAR -> "No clear difference yet";
        };
    }

    private static boolean starts(ShadowTracker.Shadow s, String prefix) { return s.strategy != null && s.strategy.startsWith(prefix); }
}
