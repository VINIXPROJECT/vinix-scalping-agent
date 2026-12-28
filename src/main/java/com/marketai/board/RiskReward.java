package com.marketai.board;

/**
 * What a trade can lose and gain, before and after charges. Gross: (entry - stop) x quantity and (target - entry) x quantity. Net: charges of the way to the stop are added to the loss,
 * charges of the way to the target are taken from the gain. The ratio is gain divided by loss. problem is set, and every figure empty, when the prices make no sense. Pure.
 */
public record RiskReward(Double risk, Double reward, Double ratio, Double netRisk, Double netReward, Double netRatio, String problem) {
    public static RiskReward of(double entry, double stop, double target, int quantity, double costToStop, double costToTarget) {
        if (!(entry > 0) || !(stop > 0) || !(stop < entry) || !(target > entry) || !Double.isFinite(target) || quantity <= 0) return new RiskReward(null, null, null, null, null, null, "The stop, entry and target do not fit together");
        double risk = (entry - stop) * quantity, reward = (target - entry) * quantity, nr = risk + costToStop, ng = reward - costToTarget;
        return new RiskReward(risk, reward, reward / risk, nr, ng, ng > 0 ? ng / nr : null, ng > 0 ? null : "Charges would eat the whole gain at the target");
    }
}
