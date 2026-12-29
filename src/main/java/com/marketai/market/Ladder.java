package com.marketai.market;

import java.time.Instant;
import java.util.List;

/** The waiting orders of one contract, best price first, as last sent. */
public record Ladder(List<Level> bids, List<Level> asks, Instant at) {
    public record Level(double price, long quantity) {}
    public Ladder { bids = List.copyOf(bids); asks = List.copyOf(asks); }

    /** Only the first levels. */
    public Ladder top(int levels) { return new Ladder(bids.subList(0, Math.min(levels, bids.size())), asks.subList(0, Math.min(levels, asks.size())), at); }
    /** The average price paid (buy) or received for the whole quantity, level by level, or NaN when less than that is waiting. Pure. */
    public double average(boolean buy, long quantity) {
        if (quantity <= 0) return Double.NaN; long left = quantity; double money = 0;
        for (var l : buy ? asks : bids) { if (!(l.price() > 0) || l.quantity() <= 0) continue; long n = Math.min(left, l.quantity()); money += n * l.price(); left -= n; if (left == 0) return money / quantity; }
        return Double.NaN;
    }
    /** How many levels that quantity needs. */
    public int levels(boolean buy, long quantity) { int n = 0; long left = quantity; for (var l : buy ? asks : bids) { if (left <= 0) break; if (!(l.price() > 0) || l.quantity() <= 0) continue; n++; left -= l.quantity(); } return n; }
    public long total(boolean buy) { return (buy ? asks : bids).stream().filter(l -> l.price() > 0).mapToLong(Level::quantity).sum(); }
}
