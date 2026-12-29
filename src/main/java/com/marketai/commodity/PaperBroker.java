package com.marketai.commodity;

import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Locale;

/** Paper only: takes the worse side of the live price plus the configured slippage. It has no access to the order code. */
@Component
public class PaperBroker implements CommodityBroker {
    private final CommodityConfig k;
    public PaperBroker(CommodityConfig k) { this.k = k; }
    @Override public boolean realMoney() { return false; }
    @Override public Fill open(CommoditySpec s, int side, Quote q, Instant now) {
        if (q == null || !q.fresh(now, 10)) return new Fill(null, "No trade in this contract in the last 10 seconds, so there is no fair price");
        double spread = q.spreadPct(); if (!Double.isFinite(spread)) return new Fill(null, "No buyer or seller is shown right now");
        if (spread > k.maxSpreadPct) return new Fill(null, String.format(Locale.ROOT, "Buyer and seller are too far apart (%.2f%%, limit %.2f%%)", spread, k.maxSpreadPct));
        if (q.bidQty() < s.perPoint() || q.askQty() < s.perPoint()) return new Fill(null, "Insufficient displayed depth for one lot (conservative quantity check)");
        double p = (side > 0 ? q.ask() : q.bid()) + side * k.slippageTicks * s.tick(); return new Fill(side > 0 ? s.up(p) : s.down(p), null);
    }
}
