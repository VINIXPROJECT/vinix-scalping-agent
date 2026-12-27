package com.marketai.domain;

import java.math.BigDecimal;

public record OptionQuote(
        String instrumentKey, String optionType, BigDecimal strike,
        BigDecimal ltp, BigDecimal bid, BigDecimal ask,
        long bidQty, long askQty, long volume, long openInterest,
        BigDecimal delta, BigDecimal iv, BigDecimal theta) {}
