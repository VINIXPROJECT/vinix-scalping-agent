package com.marketai.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "agent")
public record AgentProperties(String mode, boolean approvalRequired,
        int maxOpenPositions, int maxDailyTrades,
        double maxDailyLossPercent, double maxRiskPerTradePercent,
        double maxSpreadPercent, long minVolume, long minOpenInterest,
        int atmStrikesEachSide, long maxFeedAgeSeconds,
        long signalCooldownSeconds) {}
