package com.marketai.commodity;

import java.time.Instant;
import java.util.*;

/**
 * Who was in a hurry in one contract, buyers or sellers. ESTIMATED: the feed sends snapshots, not every trade, so the side of a trade is worked out from the quote before it. Never mixed up with
 * exchange data. delta = buyers minus sellers as a share of the known volume (-1 to 1) for 15 s, 30 s, 1, 3, 5 and 15 minutes; null = not enough was seen.
 */
public record FlowView(Map<String, Double> delta, Double book, Double known, String divergence, String zone, Double zoneDistance, String absorption, Instant at, Boolean ready, Double classified) {
    FlowView(Map<String, Double> delta, Double book, Double known, String divergence, String zone, Double zoneDistance, String absorption, Instant at) { this(delta, book, known, divergence, zone, zoneDistance, absorption, at, known != null && known >= 0.5, known); }
    static final int[] WINDOWS = {15, 30, 60, 180, 300, 900};
    static String name(int s) { return s < 60 ? s + "s" : s / 60 + "m"; }
    Double d(int seconds) { return delta.get(name(seconds)); }
    /** The same picture for a seller. */
    FlowView of(int side) {
        if (side > 0) return this; var m = new LinkedHashMap<String, Double>(); delta.forEach((a, b) -> m.put(a, b == null ? null : -b));
        return new FlowView(m, book == null ? null : -book, known, divergence == null ? null : divergence.equals("BULLISH") ? "BEARISH" : "BULLISH", zone == null ? null : zone.equals("BUY") ? "SELL" : "BUY", zoneDistance, absorption == null ? null : absorption.equals("BUYERS") ? "SELLERS" : "BUYERS", at, ready, classified);
    }
    /** How many of the known signs point up, minus those that point down, from -1 to 1; null with fewer than two signs. */
    Double agree() {
        double s = 0; int n = 0; for (Double x : Arrays.asList(d(60), d(300), book)) if (x != null) { n++; s += x > 0.1 ? 1 : x < -0.1 ? -1 : 0; } if (divergence != null) { n++; s += divergence.equals("BULLISH") ? 1 : -1; } return n < 2 ? null : s / n;
    }
}
