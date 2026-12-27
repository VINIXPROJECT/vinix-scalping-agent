package com.marketai.strategy;

import com.marketai.domain.*;
import com.marketai.market.OptionSelector;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.UUID;

@Service
public class SignalEngine {
    private final OptionSelector selector;
    public SignalEngine(OptionSelector selector) { this.selector=selector; }

    public ScalpingSignal evaluate(String underlying, OptionQuote option,
                                   Indicators indexIndicators) {
        if (option == null || indexIndicators == null || !selector.liquidEnough(option))
            return noTrade(underlying, option, "Missing indicators or option liquidity check failed");

        boolean bullish = indexIndicators.close().compareTo(indexIndicators.vwap()) > 0
                && indexIndicators.ema9().compareTo(indexIndicators.ema20()) > 0
                && indexIndicators.rsi14().doubleValue() >= 55
                && indexIndicators.relativeVolume().doubleValue() >= 1.2;
        boolean bearish = indexIndicators.close().compareTo(indexIndicators.vwap()) < 0
                && indexIndicators.ema9().compareTo(indexIndicators.ema20()) < 0
                && indexIndicators.rsi14().doubleValue() <= 45
                && indexIndicators.relativeVolume().doubleValue() >= 1.2;

        TradeAction action = TradeAction.NO_TRADE;
        String reason = "No confirmed directional setup";
        int score = 0;

        if (bullish && option.optionType().equals("CE")) {
            action=TradeAction.BUY_TO_OPEN; reason="Bullish underlying confirmation; CE candidate"; score=70;
        } else if (bearish && option.optionType().equals("PE")) {
            action=TradeAction.BUY_TO_OPEN; reason="Bearish underlying confirmation; PE candidate"; score=70;
        } else if (bearish && option.optionType().equals("CE")) {
            action=TradeAction.SELL_TO_OPEN; reason="Bearish underlying; CE short candidate - defined-risk hedge required"; score=65;
        } else if (bullish && option.optionType().equals("PE")) {
            action=TradeAction.SELL_TO_OPEN; reason="Bullish underlying; PE short candidate - defined-risk hedge required"; score=65;
        }
        return new ScalpingSignal(UUID.randomUUID(), underlying, option.instrumentKey(),
                option.optionType(), action, option.ltp(), score, reason, Instant.now());
    }

    private ScalpingSignal noTrade(String underlying, OptionQuote q, String reason) {
        return new ScalpingSignal(UUID.randomUUID(), underlying,
                q == null ? null : q.instrumentKey(), q == null ? null : q.optionType(),
                TradeAction.NO_TRADE, q == null ? null : q.ltp(), 0, reason, Instant.now());
    }
}
