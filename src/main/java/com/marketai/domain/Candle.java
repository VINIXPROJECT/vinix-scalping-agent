package com.marketai.domain;

import java.math.BigDecimal;
import java.time.Instant;

public record Candle(Instant start, BigDecimal open, BigDecimal high,
                     BigDecimal low, BigDecimal close, long volume) {}
