package com.marketai.commodity;

import java.util.*;

/** The waiting orders on both sides, best first, as last sent. Upstox sends five levels. */
public record Depth(List<Level> bids, List<Level> asks) {
    public record Level(double price, double quantity) { }
    /** price = average over the levels an order of this size would really use. */
    public record Fill(Double price, double available, String problem) { }
    static double sum(List<Level> l) { return l.stream().mapToDouble(Level::quantity).sum(); }

    /** Null when all is well: prices in order, buyers below sellers, no empty or negative numbers. */
    String problem() {
        if (bids == null || asks == null || bids.isEmpty() || asks.isEmpty()) return "Waiting orders are missing on one side";
        for (var l : List.of(bids, asks)) for (var x : l) if (!(x.price > 0) || !(x.quantity > 0) || !Double.isFinite(x.price) || !Double.isFinite(x.quantity)) return "Waiting orders have an unusable number";
        for (int i = 1; i < bids.size(); i++) if (bids.get(i).price >= bids.get(i - 1).price) return "Buyers' prices are out of order"; for (int i = 1; i < asks.size(); i++) if (asks.get(i).price <= asks.get(i - 1).price) return "Sellers' prices are out of order";
        return asks.get(0).price < bids.get(0).price ? "Buyers are above sellers" : null;
    }
    /** An order for this many lots. unit = how much of the shown quantity is one lot. Both sides must hold buffer times the order: one to get in, the other to get out again. */
    Fill take(int side, double lots, double unit, double buffer) {
        var bad = problem(); if (bad != null) return new Fill(null, 0, bad); double need = lots * unit, in = sum(side > 0 ? asks : bids), out = sum(side > 0 ? bids : asks);
        if (in < need * buffer) return new Fill(null, in / unit, String.format(Locale.ROOT, "Only %.1f lots are offered (needs %.1f)", in / unit, lots * buffer)); if (out < need * buffer) return new Fill(null, in / unit, String.format(Locale.ROOT, "Only %.1f lots wait on the other side to get out (needs %.1f)", out / unit, lots * buffer));
        double left = need, money = 0; for (var x : side > 0 ? asks : bids) { double q = Math.min(left, x.quantity); money += q * x.price; left -= q; if (left <= 1e-9) break; } return new Fill(money / need, in / unit, null);
    }

    /**
     * Upstox does not say whether MCX quantities are lots or units (barrels, kilograms). So it is worked out from what is seen: one quantity that is not a whole number of lots proves that lots are
     * meant; many quantities that all are whole lots prove units. Until then no trade is opened.
     */
    static final class Unit {
        private final double lot; private int seen; private Boolean lots;
        Unit(double lot) { this.lot = lot; if (lot <= 1) lots = true; }
        void see(Depth d) { if (lots != null || d == null || d.problem() != null) return; for (var l : List.of(d.bids, d.asks)) for (var x : l) { if (Math.abs(x.quantity / lot - Math.rint(x.quantity / lot)) > 1e-6) { lots = true; return; } seen++; } if (seen >= 60) lots = false; }
        /** How much of a shown quantity is one lot, or null while it is not known. */
        Double value() { return lots == null ? null : lots ? 1.0 : lot; }
        String text() { return lots == null ? "Not known yet whether quantities are lots or units (" + seen + " of 60 seen)" : lots ? "Quantities are in lots" : "Quantities are in units, " + (long) lot + " to a lot"; }
    }
}
