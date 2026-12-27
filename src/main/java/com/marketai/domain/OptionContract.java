package com.marketai.domain;

import java.math.BigDecimal;
import java.time.LocalDate;

public record OptionContract(
        String instrumentKey, String tradingSymbol, String underlying,
        String optionType, BigDecimal strikePrice, LocalDate expiry,
        BigDecimal tickSize, int lotSize, int freezeQuantity) {}
