package com.marketai.strategy;

import com.marketai.audit.CostModel;

import java.util.*;
import java.util.function.Function;

/**
 * Orders the options a scalp may buy by what they cost against what they can earn: how much of a normal ten-minute move is eaten by the spread, the charges
 * and time decay. Lower is better. A contract whose one-lot risk is above the budget goes last (it could only be followed on paper). Pure.
 */
public final class OptionRank {
    private OptionRank() {}

    /** Theta is per day as Upstox sends it (negative); null when the feed has none. */
    public record Greeks(double theta, double gamma, double vega) {}
    public record Ranked(OptionPicker.Candidate c, double costShare, Double thetaPerMinute, double lotRisk, boolean fits) {}

    static final int HOLD_MINUTES = 10, SESSION_MINUTES = 375;
    static final double MOVE = 2.5, STOP = 1.5; // in normal 1-minute ranges: a usual scalp target and stop

    public static Ranked rate(OptionPicker.Candidate c, Greeks g, double range1m, double riskBudget) {
        double d = Math.abs(c.delta()), move = MOVE * range1m;
        double gain = d * move + (g == null ? 0 : 0.5 * Math.abs(g.gamma()) * move * move);
        Double decay = g == null || g.theta() == 0 ? null : Math.abs(g.theta()) / SESSION_MINUTES; // the whole day's decay put into the session: the careful assumption
        double charges = c.lotSize() > 0 ? CostModel.defaults().roundTrip(c.ask(), c.ask(), c.lotSize()) / c.lotSize() : 0;
        double cost = (c.ask() - c.bid()) + charges + (decay == null ? 0 : decay * HOLD_MINUTES);
        double lotRisk = d * STOP * range1m * c.lotSize();
        return new Ranked(c, gain > 0 ? cost / gain : Double.POSITIVE_INFINITY, decay, lotRisk, !(riskBudget > 0) || lotRisk <= riskBudget);
    }

    public static List<Ranked> rank(List<OptionPicker.Candidate> all, Function<String, Greeks> greeks, double range1m, double riskBudget, int limit) {
        return all.stream().map(c -> rate(c, greeks.apply(c.key()), range1m, riskBudget))
                .sorted(Comparator.comparing((Ranked r) -> !r.fits()).thenComparingDouble(Ranked::costShare)).limit(limit).toList();
    }
}
