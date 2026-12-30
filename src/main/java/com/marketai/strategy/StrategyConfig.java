package com.marketai.strategy;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.List;

/** strategy.* settings. mode=orb (opening-range breakout on the underlying) or momentum (old premium rule). */
@Component
public class StrategyConfig {
    public final String mode;
    public final List<String> underlyings;
    public final OrbSetup.Params params;
    public final double minDelta, maxDelta, maxSpreadPct, stopBuffer, chaseR, slippagePct, costPerLot;
    public final boolean avoidExpiryDay, expiryDayPaper;
    public final double expiryMaxPremium, expiryMinPremium, expiryMaxSpreadPct;
    public final int timeStopMinutes, squareOffMinute, backtestMonths, minTrades, maxStockUnderlyings;
    public final SpreadPlanner.Params spread;
    // Scalp mode (calls and shares, long only)
    public final ScalpSetup.Params scalp;
    /** Scalp mode with the revised rule (strategy.scalp.v2, env SCALP_V2). Off until the history test favours it. */
    public final boolean scalpV2;
    /** The hours in which the scalper may send a real order. */
    public boolean realScalpHours(int minuteOfDay) { return minuteOfDay >= scalp.startMinute() && minuteOfDay <= scalp.latestEntryMinute(); }
    public final ScalpSetup.Filters scalpFilters;
    public final ScalpSetup.Extra scalpExtra;
    public final double scalpMinDelta, scalpMaxDelta;
    /** Scalp only indices that have weekly options. Off: Bank Nifty is scalped too, with its monthly option. */
    public final boolean scalpWeeklyOnly;
    public final int scalpMinDaysToExpiry;
    public final int scalpTimeStopMinutes, scalpMaxPerUnderlying;
    /** Paper scalps only (Java rules): last entry, and the minute by which they are all closed. Real orders keep scalp.latestEntryMinute and squareOffMinute. */
    public final int scalpPaperLastEntry, scalpPaperClose;
    /** For stocks in scalp mode: auto (call if one lot fits the risk, otherwise shares), call, or shares. */
    public final String scalpStockInstrument;
    /** Risk capital (MARKETAI_CAPITAL), used to estimate share charges in history tests. */
    public final double shareCapital;

    public StrategyConfig(Environment env) {
        mode = s(env, "mode", "orb");
        underlyings = Arrays.stream(s(env, "underlyings", "NSE_INDEX|Nifty 50,NSE_INDEX|Nifty Bank,BSE_INDEX|SENSEX").split(","))
                .map(String::trim).filter(x -> !x.isEmpty()).toList();
        params = new OrbSetup.Params((int) d(env, "or-minutes", 15), (int) d(env, "latest-entry-minute", 14 * 60 + 30),
                d(env, "breakout-buffer-atr", 0.10), d(env, "min-range-ratio", 0.15), d(env, "max-range-ratio", 0.90),
                d(env, "min-stop-atr", 0.5), d(env, "max-stop-atr", 2.0), d(env, "target-r", 2.0),
                !"false".equalsIgnoreCase(s(env, "trend-filter", "true")));
        minDelta = d(env, "min-delta", 0.40);
        maxDelta = d(env, "max-delta", 0.60);
        maxSpreadPct = d(env, "max-spread-pct", 1.0);
        stopBuffer = d(env, "premium-stop-buffer", 1.25);
        chaseR = d(env, "max-chase-r", 0.3);
        slippagePct = d(env, "backtest.slippage-pct", 0.005);
        costPerLot = d(env, "backtest.cost-per-lot", 60);
        avoidExpiryDay = !"false".equalsIgnoreCase(s(env, "avoid-expiry-day", "true"));
        expiryDayPaper = !"false".equalsIgnoreCase(s(env, "expiry-day.paper", "true"));
        expiryMaxPremium = d(env, "expiry-day.max-premium", 20);
        expiryMinPremium = d(env, "expiry-day.min-premium", 2);
        expiryMaxSpreadPct = d(env, "expiry-day.max-spread-pct", 5);
        timeStopMinutes = (int) d(env, "time-stop-minutes", 60);
        squareOffMinute = (int) d(env, "square-off-minute", 15 * 60 + 15);
        backtestMonths = (int) d(env, "backtest.months", 6);
        minTrades = (int) d(env, "backtest.min-trades", 30);
        maxStockUnderlyings = (int) d(env, "max-stock-underlyings", 7);
        spread = new SpreadPlanner.Params(d(env, "spread.long-min-delta", 0.40), d(env, "spread.long-max-delta", 0.60),
                d(env, "spread.short-min-delta", 0.20), d(env, "spread.short-max-delta", 0.40), (int) d(env, "spread.credit-width-strikes", 2),
                d(env, "spread.max-leg-spread-pct", 3.0), d(env, "spread.max-debit-share", 0.75), d(env, "spread.min-credit-share", 0.20));
        scalp = new ScalpSetup.Params((int) d(env, "scalp.start-minute", 9 * 60 + 25), (int) d(env, "scalp.latest-entry-minute", 14 * 60 + 45),
                (int) d(env, "scalp.ema-fast", 9), (int) d(env, "scalp.ema-slow", 21), (int) d(env, "scalp.breakout-bars", 5), (int) d(env, "scalp.atr-bars", 14),
                d(env, "scalp.min-stop-atr", 0.8), d(env, "scalp.max-stop-atr", 2.5), d(env, "scalp.target-r", 1.5),
                d(env, "scalp.max-extension-atr", 3.0), d(env, "scalp.min-volume-ratio", 1.5), (int) d(env, "scalp.valid-seconds", 120));
        scalpV2 = "true".equalsIgnoreCase(s(env, "scalp.v2", "false").trim());
        scalpFilters = scalpV2 ? new ScalpSetup.Filters(true, 0, 0) : ScalpSetup.Filters.none();
        scalpExtra = scalpV2 ? ScalpSetup.Extra.revised() : ScalpSetup.Extra.none();
        scalpPaperClose = Math.max(squareOffMinute, Math.min(15 * 60 + 29, (int) d(env, "scalp.paper-close-minute", 15 * 60 + 28)));
        scalpPaperLastEntry = Math.max(scalp.latestEntryMinute(), Math.min(scalpPaperClose - 5, (int) d(env, "scalp.paper-last-entry-minute", 15 * 60 + 20)));
        scalpMinDelta = d(env, "scalp.min-delta", 0.45);
        scalpWeeklyOnly = !"false".equalsIgnoreCase(s(env, "scalp.weekly-only", "false").trim());
        scalpMinDaysToExpiry = (int) d(env, "scalp.min-days-to-expiry", 1);
        scalpMaxDelta = d(env, "scalp.max-delta", 0.65);
        scalpTimeStopMinutes = (int) d(env, "scalp.time-stop-minutes", 15);
        scalpMaxPerUnderlying = (int) d(env, "scalp.max-per-underlying", 3);
        String si = s(env, "scalp.stock-instrument", "auto").toLowerCase(java.util.Locale.ROOT);
        double cap;
        try { cap = Double.parseDouble(env.getProperty("MARKETAI_CAPITAL", "5000")); } catch (NumberFormatException e) { cap = 5000; }
        shareCapital = cap > 0 ? cap : 5000;
        scalpStockInstrument = java.util.List.of("auto", "call", "shares").contains(si) ? si : "auto";
    }

    /** Mode from application.yml; the dashboard switch (StrategyService.mode) overrides it at runtime. */
    public boolean orb() { return !"momentum".equalsIgnoreCase(mode); }

    private static String s(Environment env, String k, String def) {
        String v = env.getProperty("strategy." + k);
        return v == null || v.isBlank() ? def : v.trim();
    }

    private static double d(Environment env, String k, double def) {
        try { return Double.parseDouble(s(env, k, String.valueOf(def))); } catch (NumberFormatException e) { return def; }
    }
}
