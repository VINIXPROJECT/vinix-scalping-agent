package com.marketai.market;

import com.marketai.domain.MarketTick;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;

/**
 * Price, best bid and ask, and order book of one contract as they stood together. Each may be fresh by itself and still not belong to the others; a price worked out from such a mix was never
 * there to be paid. problem = "CODE | what was seen | what is needed", or null when the three fit. Pure.
 */
public record Moment(MarketTick tick, Ladder ladder, String problem) {
    /** maxDepthMs: how old the order book may be. maxSkewMs: how far the arrival of quote and order book may lie apart. */
    public static Moment of(MarketTick t, Ladder l, Instant now, long maxDepthMs, long maxSkewMs) {
        if (t == null || t.bid() == null || t.ask() == null || t.bid().signum() <= 0 || t.ask().compareTo(t.bid()) < 0) return new Moment(t, l, "NO_OPTION_PRICE | no usable bid and ask | a current quote");
        if (l == null || l.asks().isEmpty() || l.bids().isEmpty()) return no(t, l, "NO_DEPTH", "no order book", "an order book of at most " + maxDepthMs + " ms");
        long old = ms(l.at(), now), apart = Math.abs(ms(l.at(), t.receivedTime())), trade = ms(t.exchangeTime(), t.receivedTime());
        if (old > maxDepthMs || old < -maxSkewMs) return no(t, l, "STALE_DEPTH", old + " ms old", "at most " + maxDepthMs + " ms");
        if (apart > maxSkewMs) return no(t, l, "DEPTH_TIME_MISMATCH", "quote and order book " + apart + " ms apart", "at most " + maxSkewMs + " ms");
        if (trade < -2000 || trade > 10_000) return no(t, l, "TRADE_TIME_MISMATCH", trade < 0 ? "last trade " + -trade + " ms after the quote" : "last trade " + trade + " ms before the quote", "0 to 10000 ms before it");
        double bid = l.bids().get(0).price(), ask = l.asks().get(0).price();
        if (BigDecimal.valueOf(bid).compareTo(t.bid()) != 0 || BigDecimal.valueOf(ask).compareTo(t.ask()) != 0) return no(t, l, "DEPTH_PRICE_MISMATCH", String.format(Locale.ROOT, "order book %.2f / %.2f, quote %s / %s", bid, ask, t.bid(), t.ask()), "the same best prices");
        return new Moment(t, l, null);
    }
    private static Moment no(MarketTick t, Ladder l, String code, String seen, String need) { return new Moment(t, l, code + " | " + seen + " | " + need); }
    private static long ms(Instant from, Instant to) { return Duration.between(from, to).toMillis(); }
}
