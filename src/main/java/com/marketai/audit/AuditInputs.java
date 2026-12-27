package com.marketai.audit;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/** Everything the auditor needs, already fetched. Keeps Auditor free of I/O so it is unit-testable. */
public record AuditInputs(
        String instrumentKey, String symbol, String underlyingKey, String underlyingSymbol, boolean index,
        String optionType, LocalDate expiry, int lotSize,
        boolean tickFresh, double bid, double ask, double ltp, long bidQty, long askQty, double delta,
        int quantity, double entry, double stop, double target,
        Instant now,
        List<Ohlcv> optionMinutes, List<Ohlcv> underlyingMinutes, List<Ohlcv> underlyingDaily,
        List<Ohlcv> vixMinutes, List<Ohlcv> vixDaily,
        Set<String> banned, List<Event> events, Fundamentals fundamentals, boolean fundamentalsLoaded,
        Check setupEvidence, double underlyingStop, double underlyingTarget, int timeStopMinute,
        double brokerFunds, boolean adviceOnly) {

    /** setupEvidence: history-test result of the strategy (replaces the premium-momentum replay when not null).
     *  underlyingStop/Target: the strategy's exit levels on the underlying (0 = none). timeStopMinute: -1 = none.
     *  brokerFunds: Upstox available margin (NaN = unknown). adviceOnly: a spread idea you place yourself. */
    public boolean hasUnderlyingLevels() { return underlyingStop > 0 && underlyingTarget > 0; }
}
