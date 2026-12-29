package com.marketai.strategy;

import java.util.List;

/**
 * The Executioner's exit policy: a stop that only ever moves in the trade's favour.
 * Up 1.0R (R = the distance from entry to the original stop): the stop moves to the entry (breakeven).
 * Up 1.5R: the stop trails 0.5R behind the best price so far.
 * It never loosens a stop and never touches the target or the time exit. The forward test measures it on every closed trade (rTrail against r);
 * live trades use it only once that record has proven it helps (at least MIN_TRADES tracked trades and an average gain of at least MIN_GAIN_R).
 */
public final class ExitPolicy {
    private ExitPolicy() { }

    public static final double BREAKEVEN_AT_R = 1.0, TRAIL_AT_R = 1.5, TRAIL_GAP_R = 0.5, MIN_GAIN_R = 0.05;
    public static final int MIN_TRADES = 20;

    /** The stop to use now, given the best underlying price seen since entry (highest for a call, lowest for a put). Pure. */
    public static double trailedStop(boolean up, double entry, double initialStop, double best) {
        double risk = Math.abs(entry - initialStop);
        if (!(risk > 0) || Double.isNaN(best)) return initialStop;
        double gain = up ? best - entry : entry - best;
        double cand = initialStop;
        if (gain >= TRAIL_AT_R * risk) cand = up ? best - TRAIL_GAP_R * risk : best + TRAIL_GAP_R * risk;
        else if (gain >= BREAKEVEN_AT_R * risk) cand = entry;
        return up ? Math.max(initialStop, cand) : Math.min(initialStop, cand);
    }

    public record Evidence(int tracked, double avgR, double avgRTrail, boolean proven, int priced, double avgInr, double avgInrTrail) {
        public Evidence(int tracked, double avgR, double avgRTrail, boolean proven) { this(tracked, avgR, avgRTrail, proven, 0, 0, 0); }
    }

    /** The same evidence for one kind of strategy ("scalper", "ideas" or "rules"): a trail that suits a 2R trade says nothing about a 1R scalp. */
    public static Evidence evidence(List<ShadowTracker.Shadow> closed, String group) {
        return evidence(closed.stream().filter(s -> ShadowTracker.groupOf(s.strategy).equals(group)).toList());
    }

    /**
     * May the rule move the exit of a real position? The 20 trades and 0.05R of evidence() only say that it is worth a closer look. For real money the gain must also show on the later 40% of the
     * trades, which nobody has used to choose anything: at least 20 of them on 5 days, and clearly above chance.
     */
    public static boolean approved(List<ShadowTracker.Shadow> closed, String group) {
        if (!evidence(closed, group).proven()) return false; var l = closed.stream().filter(s -> ShadowTracker.groupOf(s.strategy).equals(group) && s.trailTracked && s.trailPnlKnown && ShadowTracker.verified(s) && s.created != null && s.entry > s.premiumStop && s.quantity > 0).sorted(java.util.Comparator.comparing((ShadowTracker.Shadow s) -> s.created)).toList();
        var later = l.subList((int) Math.floor(l.size() * .6), l.size()); return ExitTrials.holdsLater(later.stream().map(s -> (s.trailPnlInr - s.pnlInr) / ((s.entry - s.premiumStop) * s.quantity * (s.riskScale > 0 ? s.riskScale : 1))).toList(), later.stream().map(s -> com.marketai.audit.Candles.day(s.created)).distinct().count());
    }

    /** How the policy would have done on the closed single-leg trades that were tracked with it. Pure. */
    public static Evidence evidence(List<ShadowTracker.Shadow> closed) {
        int n = 0, p = 0; double sr = 0, st = 0, ir = 0, it = 0;
        for (var s : closed) {
            if (!s.trailTracked) continue;
            n++; sr += s.r; st += s.rTrail;
            if (s.trailPnlKnown && ShadowTracker.verified(s)) { p++; ir += s.pnlInr; it += s.trailPnlInr; }
        }
        double ar = n == 0 ? 0 : sr / n, at = n == 0 ? 0 : st / n;
        // once enough trades carry real option prices, the trail must also have made more money, not only more R
        boolean money = p < MIN_TRADES || it > ir;
        return new Evidence(n, ar, at, n >= MIN_TRADES && at - ar >= MIN_GAIN_R && money, p, p == 0 ? 0 : ir / p, p == 0 ? 0 : it / p);
    }
}
