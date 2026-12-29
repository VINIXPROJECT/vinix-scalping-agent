package com.marketai.ai;

import java.util.List;

/**
 * One set of rules of the local scalper. NOW is what the normal scalper uses. The others are only followed on paper on the same candles, so the sets can be compared on the same setups and the
 * same purchases. oldPremium and oldBreaks bring back how local-v3 judged the option's last minute and a break that is a candle or two old. bonus = points a confirmed break gets on top of the
 * evidence. Those points partly repeat what the confirmation already asked for, which is why two sets give fewer or none. minBreak = the least score of a break; reversals keep theirs.
 */
public record LocalRules(String id, String label, boolean oldPremium, boolean oldBreaks, int bonus, int minBreak) {
    public static final int BONUS = 15;
    public static final LocalRules NOW = new LocalRules("now", "Rules of now", false, false, BONUS, LocalStrategySelector.MIN_SCORE);
    public static final LocalRules OLD = new LocalRules("v3", "Before (local-v3)", true, true, BONUS, LocalStrategySelector.MIN_SCORE);
    public static final List<LocalRules> ALL = List.of(NOW, OLD, new LocalRules("bonus5", "Break bonus 5 instead of 15", false, false, 5, LocalStrategySelector.MIN_SCORE),
            new LocalRules("bonus0", "No break bonus", false, false, 0, LocalStrategySelector.MIN_SCORE), new LocalRules("min65", "Break needs a score of 65", false, false, BONUS, 65));
    /** The name of the fact on a paper trade: 1 = this set would have bought it. */
    public String fact() { return "set:" + id; }
}
