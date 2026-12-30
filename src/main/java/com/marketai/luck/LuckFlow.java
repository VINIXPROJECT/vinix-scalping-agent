package com.marketai.luck;

import com.marketai.domain.MarketTick;
import com.marketai.flow.FlowTracker;
import com.marketai.market.Ladder;

import java.time.Instant;
import java.util.ArrayDeque;

/**
 * What the near-month future of one index says, worked out from every update of its price and order book. One bucket per second, five and a half minutes long. The feed sends snapshots and not
 * every order or trade, so order flow and the side of a trade are estimates. Used by one thread only.
 */
final class LuckFlow {
    static final int KEEP = 330, FLOW = 10, BASE = 300; private static final double[] WEIGHT = {1, .8, .6, .4, .2};

    /**
     * obi: waiting buyers against waiting sellers over five levels, nearer levels count more, average of two seconds (-1 to 1). ofi: what was added and taken away at the best prices in ten
     * seconds, against the usual size there. cvdZ: buyers minus sellers of the last ten seconds, in standard deviations from the last five minutes. slope: the same over five seconds as a share
     * (-1 to 1). tilt: where the size-weighted middle lies between bid and ask (-1 to 1). range: the normal height of one minute. pace: trades per second now, against normal. trend: how straight
     * price went in five minutes (0 to 1). problem: why none of it can be used yet, or null.
     */
    record Read(Instant at, double price, double bid, double ask, double micro, double tilt, double obi, double ofi, double cvdZ, double slope, double range, double pace, double normalPace, double trend, long warm, String problem) {
        double spread() { return ask - bid; }
        double paceRatio() { return normalPace > 0 ? pace / normalPace : Double.NaN; }
    }

    private static final class Sec { final long s; double net, vol, ofi, obi, depth, hi = -1e18, lo = 1e18, last; int books, trades; Sec(long s) { this.s = s; } }
    private final ArrayDeque<Sec> secs = new ArrayDeque<>();
    private long volume, first; private double bid, ask, ltp, tilt, micro, obiNow; private long bidQ, askQ; private int dir; private Instant at;

    /** After a gap nothing before it may be mixed with what comes now. */
    void reset() { secs.clear(); volume = 0; bid = ask = ltp = 0; bidQ = askQ = 0; dir = 0; first = 0; at = null; }
    Instant at() { return at; }

    void on(MarketTick t, Ladder l, Instant now) {
        if (t.ltp() == null || t.ltp().signum() <= 0 || at != null && now.isBefore(at)) return;
        long s = now.getEpochSecond(); var b = secs.peekLast(); if (b == null || b.s != s) { b = new Sec(s); secs.addLast(b); while (secs.size() > KEEP || !secs.isEmpty() && s - secs.peekFirst().s > KEEP) secs.removeFirst(); }
        if (first == 0) first = s; double px = t.ltp().doubleValue(), nb = t.bid() == null ? 0 : t.bid().doubleValue(), na = t.ask() == null ? 0 : t.ask().doubleValue(); long nbq = t.bidQty(), naq = t.askQty();

        long added = volume > 0 ? t.volume() - volume : 0; if (added > 0) { dir = FlowTracker.side(px, bid, ask, ltp, dir); b.net += dir * (double) added; b.vol += added; b.trades++; } if (t.volume() > 0) volume = Math.max(volume, t.volume());
        if (nb > 0 && na >= nb) {
            if (bid > 0 && ask > 0) b.ofi += (nb >= bid ? nbq : 0) - (nb <= bid ? bidQ : 0) - (na <= ask ? naq : 0) + (na >= ask ? askQ : 0);
            double q = nbq + naq; micro = q > 0 ? (nb * naq + na * nbq) / q : (nb + na) / 2; tilt = na > nb ? (micro - (nb + na) / 2) / ((na - nb) / 2) : 0; obiNow = obi(l, nbq, naq);
            b.obi += obiNow; b.depth += q / 2; b.books++; bid = nb; ask = na; bidQ = nbq; askQ = naq;
        }
        ltp = px; b.hi = Math.max(b.hi, px); b.lo = Math.min(b.lo, px); b.last = px; at = now;
    }
    static double obi(Ladder l, long bidQ, long askQ) {
        double b = 0, a = 0; if (l != null) for (int i = 0; i < WEIGHT.length; i++) { if (i < l.bids().size() && l.bids().get(i).price() > 0) b += WEIGHT[i] * l.bids().get(i).quantity(); if (i < l.asks().size() && l.asks().get(i).price() > 0) a += WEIGHT[i] * l.asks().get(i).quantity(); }
        if (!(a + b > 0)) { b = bidQ; a = askQ; } return a + b > 0 ? (b - a) / (a + b) : 0;
    }

    Read read(Instant now, int warmSeconds) {
        long s = now.getEpochSecond(), warm = first == 0 ? 0 : s - first; double ob = 0, obN = 0, of = 0, dep = 0, depN = 0, n5 = 0, v5 = 0, n10 = 0; int tr10 = 0, trAll = 0, blocks = (int) Math.min(BASE / FLOW, (warm - FLOW) / FLOW); var base = new double[Math.max(0, blocks)];
        double[] hi = new double[5], lo = new double[5]; java.util.Arrays.fill(hi, -1e18); java.util.Arrays.fill(lo, 1e18); double way = 0, start = Double.NaN, prev = Double.NaN, end = Double.NaN; long step = Long.MIN_VALUE;
        for (var b : secs) {
            long ago = s - b.s; if (ago < 0) continue; if (ago < 2) { ob += b.obi; obN += b.books; }
            if (ago < 5) { n5 += b.net; v5 += b.vol; } if (ago < FLOW) { n10 += b.net; of += b.ofi; dep += b.depth; depN += b.books; tr10 += b.trades; } else { int k = (int) ((ago - FLOW) / FLOW); if (k < base.length) base[k] += b.net; trAll += b.trades; }
            int m = (int) (ago / 60); if (m < 5) { hi[m] = Math.max(hi[m], b.hi); lo[m] = Math.min(lo[m], b.lo); }
            if (ago <= BASE) { if (Double.isNaN(start)) start = prev = b.last; if (b.s / 10 != step) { step = b.s / 10; way += Math.abs(b.last - prev); prev = b.last; } end = b.last; }
        }
        double range = 0; int mins = 0; for (int m = 0; m < 5; m++) if (warm >= 60L * (m + 1) - 5 && hi[m] > lo[m]) { range += hi[m] - lo[m]; mins++; } range = mins == 0 ? 0 : range / mins;
        double mean = 0, var = 0; for (double x : base) mean += x; mean = base.length == 0 ? 0 : mean / base.length; for (double x : base) var += (x - mean) * (x - mean); double sd = base.length < 2 ? 0 : Math.sqrt(var / (base.length - 1)), z = sd > 0 ? (n10 - mean) / sd : 0;
        String no = at == null ? "No price of the future yet" : warm < warmSeconds ? "Learning what is normal: " + warm + " of " + warmSeconds + " seconds" : !(bid > 0 && ask > bid) ? "The future has no usable bid and ask" : !(range > 0) ? "Price has not moved yet" : !(sd > 0) ? "Too few trades in the future" : null;
        way += Double.isNaN(end) ? 0 : Math.abs(end - prev);
        return new Read(at, ltp, bid, ask, micro, tilt, obN > 0 ? ob / obN : obiNow, dep > 0 ? of / (dep / depN) : 0, z, v5 > 0 ? n5 / v5 : 0, range, tr10 / (double) FLOW, warm > FLOW ? trAll / (double) Math.min(KEEP - FLOW, warm - FLOW) : 0, way > 0 ? Math.abs(end - start) / way : 0, warm, no);
    }
}
