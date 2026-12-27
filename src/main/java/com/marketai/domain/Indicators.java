package com.marketai.domain;

import java.math.BigDecimal;

public record Indicators(BigDecimal close, BigDecimal vwap,
        BigDecimal ema9, BigDecimal ema20, BigDecimal rsi14,
        BigDecimal relativeVolume) {}
