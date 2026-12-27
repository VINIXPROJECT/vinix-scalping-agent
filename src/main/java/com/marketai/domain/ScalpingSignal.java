package com.marketai.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record ScalpingSignal(UUID id, String underlying,
        String instrumentKey, String optionType, TradeAction action,
        BigDecimal referencePrice, int ruleScore, String rationale,
        Instant createdAt) {}
