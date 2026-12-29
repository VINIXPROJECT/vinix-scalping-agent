package com.marketai.audit;

import java.util.function.Function;

/** Thresholds for the pre-trade audit. Every value can be overridden with an audit.* property. */
public final class AuditConfig {
    public final double maxSpreadPct, warnSpreadPct;
    public final long maxCandleLagSeconds;
    public final int warnMissingMinutes, blockMissingMinutes, minOptionBarsToday, minUnderlyingBarsToday;
    public final double stopPct, targetPct, slippageBps;
    public final int backtestMinTrades;
    public final double backtestWarnWinRatePct, nearLevelPct;
    public final int noEntryAfterMinute, lateWarnMinute, earlyWarnMinute, squareOffMinute, timeStopMinutes;
    public final double vixWarnLevel, vixWarnChangePct, vixBlockChangePct;
    public final int eventLookaheadDays;
    public final double pledgeWarnPct, pledgeBlockPct;
    public final int fundamentalsMaxAgeDays;
    public final boolean requireFundamentals;
    public final double warnCostShare, maxCostShare, warnNetRR, minNetRR, paperMinNetRR, moveRatioWarn, moveRatioBlock;
    public final double levelsWarnShare;
    public final CostModel cost;

    public AuditConfig(Function<String, String> p) {
        maxSpreadPct = d(p, "max-spread-pct", 2.0);
        warnSpreadPct = d(p, "warn-spread-pct", 1.0);
        maxCandleLagSeconds = (long) d(p, "max-candle-lag-seconds", 180);
        warnMissingMinutes = (int) d(p, "warn-missing-minutes", 3);
        blockMissingMinutes = (int) d(p, "block-missing-minutes", 10);
        minOptionBarsToday = (int) d(p, "min-option-bars-today", 10);
        minUnderlyingBarsToday = (int) d(p, "min-underlying-bars-today", 15);
        stopPct = d(p, "stop-pct", 5);
        targetPct = d(p, "target-pct", 10);
        slippageBps = d(p, "slippage-bps", 5);
        backtestMinTrades = (int) d(p, "backtest-min-trades", 8);
        backtestWarnWinRatePct = d(p, "backtest-warn-win-rate-pct", 30);
        nearLevelPct = d(p, "near-level-pct", 0.15);
        noEntryAfterMinute = (int) d(p, "no-entry-after-minute", 15 * 60 + 15);
        lateWarnMinute = (int) d(p, "late-warn-minute", 15 * 60);
        earlyWarnMinute = (int) d(p, "early-warn-minute", 9 * 60 + 30);
        squareOffMinute = (int) d(p, "square-off-minute", 15 * 60 + 15); // same as strategy.square-off-minute
        timeStopMinutes = (int) d(p, "time-stop-minutes", 30);
        vixWarnLevel = d(p, "vix-warn-level", 22);
        vixWarnChangePct = d(p, "vix-warn-change-pct", 6);
        vixBlockChangePct = d(p, "vix-block-change-pct", 15);
        eventLookaheadDays = (int) d(p, "event-lookahead-days", 2);
        pledgeWarnPct = d(p, "pledge-warn-pct", 25);
        pledgeBlockPct = d(p, "pledge-block-pct", 50);
        fundamentalsMaxAgeDays = (int) d(p, "fundamentals-max-age-days", 150);
        requireFundamentals = "true".equalsIgnoreCase(s(p, "require-fundamentals", "false"));
        warnCostShare = d(p, "warn-cost-share", 0.20);
        maxCostShare = d(p, "max-cost-share", 0.35);
        warnNetRR = d(p, "warn-net-rr", 1.5);
        minNetRR = d(p, "min-net-rr", 1.2);
        paperMinNetRR = Math.min(minNetRR, d(p, "paper-min-net-rr", 0.8));
        moveRatioWarn = d(p, "move-ratio-warn", 2.5);
        moveRatioBlock = d(p, "move-ratio-block", 5.0);
        levelsWarnShare = d(p, "levels-warn-share", 0.75);
        cost = new CostModel(d(p, "cost.brokerage-per-order", 20.0), d(p, "cost.brokerage-cap-pct", 100),
                d(p, "cost.stt-sell-pct", 0.15), d(p, "cost.exchange-pct", 0.03552),
                d(p, "cost.sebi-per-crore", 10.0), d(p, "cost.stamp-buy-pct", 0.003), d(p, "cost.gst-pct", 18.0));
    }

    public static AuditConfig defaults() { return new AuditConfig(k -> null); }

    private static String s(Function<String, String> p, String key, String def) {
        String v = p.apply("audit." + key);
        return v == null || v.isBlank() ? def : v.trim();
    }

    private static double d(Function<String, String> p, String key, double def) {
        try { return Double.parseDouble(s(p, key, String.valueOf(def))); } catch (NumberFormatException e) { return def; }
    }
}
