package com.marketai.domain;

import java.math.BigDecimal;
import java.time.Instant;

public record MarketTick(
        String instrumentKey, BigDecimal ltp, BigDecimal bid,
        BigDecimal ask, long bidQty, long askQty, long volume,
        long openInterest, BigDecimal delta, BigDecimal iv,
        Instant exchangeTime, Instant receivedTime) {}
