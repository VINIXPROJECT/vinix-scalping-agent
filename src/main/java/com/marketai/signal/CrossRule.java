package com.marketai.signal;

import com.marketai.audit.*;

import java.time.Instant;
import java.util.*;

/**
 * The Golden / Death Cross rule for paper trades: EMA 50 through EMA 200 on finished 5-minute candles. A cross alone is not enough. It waits up to WAIT candles until the
 * averages have really moved apart and point the right way; an opposite cross of the faster averages in the meantime ends it for good.
 * Everything is worked out from the candles, so a restart of the app comes to the same answer. Pure: it knows nothing about orders.
 */
public final class CrossRule {
    private CrossRule() {}

    public static final int WAIT = 6, MINUTES = 30, SWING = 6;                       // candles to wait, minutes to hold, candles for the last high or low
    static final double APART = 0.15, FAST_SLOPE = 0.10, SLOW_AGAINST = 0.03;        // in normal 5-minute candles; slopes over 3 candles
    static final double DIRECT = 0.25, ALIVE = 0.6;                                  // share of the last hour's movement that led somewhere; candle size against its own normal
    public static final double REWARD = 2.0, MIN_STOP = 0.6, MAX_STOP = 2.5, BUFFER = 0.1;

    public enum State { WAIT, CANCELLED, SKIP, READY }
    /** id names the cross. stop and target are index prices; NaN unless READY. problem = in fixed words, without numbers, so the same answer is counted once. */
    public record Read(String id, EmaCross.Cross cross, State state, String problem, double stop, double target, double apart, double fastSlope, double slowSlope, double direct, int score) {
        public boolean put() { return !cross.up(); }
        public Map<String, Double> facts() {
            var m = new LinkedHashMap<String, Double>(); m.put("crossUp", cross.up() ? 1.0 : 0.0); m.put("crossApart", apart); m.put("crossFastSlope", fastSlope); m.put("crossSlowSlope", slowSlope); m.put("crossDirect", direct); m.put("crossAge", (double) cross.barsAgo()); return m;
        }
    }
    public static String id(EmaCross.Cross c) { return c.fast() + "/" + c.slow() + "|" + (c.up() ? "UP" : "DOWN") + "|" + c.at(); }

    /** five: finished 5-minute candles, oldest first. regime: what the 1-minute reading calls the market, or null. Null = no cross to follow. */
    public static Read read(List<Ohlcv> five, double spot, String regime, Instant now) {
        if (five == null || !(spot > 0)) return null; var s = EmaCross.read(five); if (s == null || SignalDesk.emaProblem(s, now) != null) return null;
        var c = s.fresh(50, 200, WAIT); if (c == null || !Candles.day(c.at()).equals(Candles.day(now))) return null;
        int n = five.size(), at = n - 1 - c.barsAgo(), d = c.up() ? 1 : -1; double atr = Candles.averageRange(five, 14); if (!(atr > 0)) return null;
        double[] e13 = EmaCross.ema(five, 13), e26 = EmaCross.ema(five, 26), e50 = EmaCross.ema(five, 50), e200 = EmaCross.ema(five, 200);
        double apart = d * (e50[n - 1] - e200[n - 1]) / atr, fast = d * (e50[n - 1] - e50[n - 4]) / atr, slow = d * (e200[n - 1] - e200[n - 4]) / atr, path = 0;
        for (int i = n - 12; i < n; i++) path += Math.abs(five.get(i).close() - five.get(i - 1).close());
        double direct = path > 0 ? d * (five.get(n - 1).close() - five.get(n - 13).close()) / path : 0;
        int score = (int) Math.round(Math.max(0, Math.min(100, 55 + 15 * Math.min(1, Math.max(0, apart) / 0.5) + 10 * Math.min(1, Math.max(0, fast) / 0.4) + 20 * Math.min(1, Math.max(0, direct)))));
        for (int i = at + 1; i < n; i++) if (d * (e13[i] - e26[i]) < 0 && d * (e13[i - 1] - e26[i - 1]) >= 0) return no(c, State.CANCELLED, "an opposite cross came before the entry", apart, fast, slow, direct, score);
        boolean last = c.barsAgo() >= WAIT;
        if (apart < APART) return no(c, last ? State.SKIP : State.WAIT, last ? "the two averages never moved clearly apart" : "waiting: the two averages are still too close together", apart, fast, slow, direct, score);
        if (fast < FAST_SLOPE || slow < -SLOW_AGAINST) return no(c, last ? State.SKIP : State.WAIT, last ? "the averages never pointed clearly this way" : "waiting: the averages do not point clearly this way yet", apart, fast, slow, direct, score);
        if ("SIDEWAYS".equals(regime) || direct < DIRECT) return no(c, State.SKIP, "the market is going sideways", apart, fast, slow, direct, score);
        if ("LOW_VOLATILITY".equals(regime) || quiet(five, atr)) return no(c, State.SKIP, "the market is barely moving", apart, fast, slow, direct, score);
        double edge = c.up() ? Double.MAX_VALUE : -Double.MAX_VALUE; for (int i = n - SWING; i < n; i++) edge = c.up() ? Math.min(edge, five.get(i).low()) : Math.max(edge, five.get(i).high());
        double stop = edge - d * BUFFER * atr, risk = d * (spot - stop);
        if (risk < MIN_STOP * atr) { risk = MIN_STOP * atr; stop = spot - d * risk; }
        if (risk > MAX_STOP * atr) return no(c, State.SKIP, "the last high or low is too far away for a stop", apart, fast, slow, direct, score);
        return new Read(id(c), c, State.READY, null, stop, spot + d * REWARD * risk, apart, fast, slow, direct, score);
    }
    private static Read no(EmaCross.Cross c, State s, String why, double a, double f, double sl, double d, int score) { return new Read(id(c), c, s, why, Double.NaN, Double.NaN, a, f, sl, d, score); }
    /** Candles much smaller than their own normal size of the last 100. */
    private static boolean quiet(List<Ohlcv> five, double atr) { var r = five.subList(Math.max(0, five.size() - 114), five.size() - 14).stream().mapToDouble(b -> b.high() - b.low()).sorted().toArray(); return r.length >= 40 && atr < ALIVE * r[r.length / 2]; }

    /** The price has moved since the reading: is the plan still sound? The same questions as for a scalp, with this rule's own distances. */
    public static String invalid(boolean put, double stop, double target, double spot, double range1) { return invalid(put, stop, target, spot, range1, 1.2); }
    public static String invalid(boolean put, double stop, double target, double spot, double range1, double minReward) {
        if (!(spot > 0) || !(range1 > 0) || !Double.isFinite(stop) || !Double.isFinite(target)) return "missing price data";
        if (put ? !(target < spot && spot < stop) : !(stop < spot && spot < target)) return "price is already beyond the stop or the target";
        double risk = Math.abs(spot - stop), reward = Math.abs(target - spot);
        return reward < minReward * risk ? "the reward is too small for the risk now" : risk < 0.5 * range1 || risk > 8 * range1 ? "the stop is too close or too far away" : null;
    }
}
