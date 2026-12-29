package com.marketai.commodity;

import java.time.Instant;

/**
 * Where an order goes. The strategy and the desk only know this interface. This phase has one version, PaperBroker, which writes the trade down and sends nothing anywhere.
 * A later real-money phase would add a second version here, with its own switch and its own checks.
 */
public interface CommodityBroker {
    /** Seconds since the last trade in the contract. The buyer's and seller's prices themselves must be newer (see fresh); mini contracts can go half a minute without a trade. */
    int TRADED_WITHIN = 60;
    record Quote(double last, double bid, double ask, double volume, double oi, Instant tradedAt, Instant seenAt, double bidQty, double askQty, Depth depth) {
        Quote(double last, double bid, double ask, double volume, double oi, Instant tradedAt, Instant seenAt) { this(last, bid, ask, volume, oi, tradedAt, seenAt, 0, 0, null); }
        Quote(double last, double bid, double ask, double volume, double oi, Instant tradedAt, Instant seenAt, double bidQty, double askQty) { this(last, bid, ask, volume, oi, tradedAt, seenAt, bidQty, askQty, null); }
        boolean fresh(Instant now, int seconds) { return last > 0 && seenAt != null && !seenAt.isAfter(now) && seenAt.plusSeconds(10).isAfter(now) && tradedAt != null && !tradedAt.isAfter(now) && tradedAt.plusSeconds(seconds).isAfter(now); }
        double spreadPct() { return bid > 0 && ask > 0 && ask >= bid ? (ask - bid) / last * 100 : Double.NaN; }
    }
    /** Price filled, or null with the reason why not. A refused order opens no trade. */
    record Fill(Double price, String problem) { }

    boolean realMoney();
    Fill open(CommoditySpec s, int side, Quote q, Instant now);
}
