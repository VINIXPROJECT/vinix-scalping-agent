package com.marketai.ai;

import java.util.*;

/**
 * Decides which index goes first when several have a trade at the same moment. Only trades that passed the same entry checks are compared, and all of them on one scale:
 * the model's expected result when it has one for every candidate, otherwise the rule score for all. Taking only one is the allocation step (the indices move together). Pure.
 */
public final class CrossIndexRanker {
    private CrossIndexRanker() {}

    /** refusal null = passed the entry checks. expectedR null = no model. */
    public record Candidate(String symbol, String refusal, double ruleScore, Double expectedR) {}

    /** The eligible candidates, best first. */
    public static List<Candidate> rank(List<Candidate> all) {
        var ok = all.stream().filter(c -> c.refusal() == null).toList();
        boolean model = !ok.isEmpty() && ok.stream().allMatch(c -> c.expectedR() != null && Double.isFinite(c.expectedR()));
        return ok.stream().sorted(Comparator.comparingDouble((Candidate c) -> model ? -c.expectedR() : -c.ruleScore()).thenComparing(Candidate::symbol)).toList();
    }

    /** True only when a model expects a profit after costs. A trade without this may still be followed on paper to collect data. */
    public static boolean modelApproves(Double expectedR) { return expectedR != null && expectedR > 0; }
}
