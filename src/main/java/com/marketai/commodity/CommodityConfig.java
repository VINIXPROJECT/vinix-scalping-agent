package com.marketai.commodity;

import org.springframework.core.env.Environment;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.*;

/** Every number the commodity module uses. The defaults below are also the ones in application.yml (section "commodity"). Nothing here touches the stock trading settings. */
@Component
public class CommodityConfig {
    /* on or off, and the mode. Only "paper" exists in this phase; any other word stops new trades. */
    public boolean enabled = true, telegram = true;
    public String mode = "paper";
    public int frame = 5;                      // minutes per candle: 5 or 15

    /* which rules: "ema-cross-regime" (ema-cross-both, only when the Market type agent agrees), "ema-cross-both" (buy and sell, stop behind the 50 EMA, see CrossStrategy), "ema-cross-both-close" (stop at the crossing price), "ema-cross" (that stop, buy only) or "ema-fib" (the oldest) */
    public String strategy = CrossStrategy.REGIME;
    /* the Market type agent for ema-cross-regime: a buy needs a confirmed up trend, a sell a confirmed down trend. Breaking out and very jumpy markets are refused unless allowed here. */
    public boolean regimeBreakout = false, regimeJumpy = false;
    /** ADX a trend needs, per commodity; read from commodity.lab.<id>.adx-trend so the desk and the lab use one number. */
    public Map<String, Double> adxTrend = defaultsAdx();
    public int crossWait = 12;                 // candles after the cross in which the confirmation must come
    public double crossMinStopAtr = 0.3;       // closer to the entry than this is no real stop

    /* 50 EMA signal */
    public int ema = 50, confirmBars = 4, sideBars = 6, retestMaxBars = 48;
    public boolean longRetest = false, shortRetest = true;
    public double awayAtr = 0.5, retestAtr = 0.15, maxStretchAtr = 1.5;
    /* price action, momentum, volume */
    public double minBody = 0.3, minCloseAt = 0.6, minRsi = 52, minVolume = 1.0, minLots = 5;
    /* Fibonacci */
    public int fibBars = 60;
    public double fibMin = 0.382, fibMax = 0.786, fibTolerance = 0.02, minLegAtr = 3, maxExtension = 2.618;
    /* stop and target */
    public int structureBars = 5;
    public double bufferAtr = 0.15, minStopAtr = 0.8, maxStopAtr = 3, targetR = 3, breakEvenR = 2, trailFromR = 0, trailGapR = 2;
    /* money */
    public double minNetR = 0.8;
    public int maxHoldingMinutes = 90;
    public double maxRisk = 3000, dailyLoss = 6000, maxCostShare = 0.25, hitRateGoal = 40;
    public Map<String, Double> maxRiskOf = Map.of();
    public int maxTradesPerDay = 6, maxTradesEach = 3, coolOffMinutes = 30;
    /* Main paper portfolio, independent from the lab and never a real order. */
    public double portfolioCapital = 500_000, portfolioOpenRisk = 6_000, portfolioMaxDrawdown = 20_000, portfolioInvalidationAtr = 0.5, portfolioMaxDepthTicks = 2;
    /** Losing trades per commodity per trading day, buys and sells together; after that no new entry in that commodity until the next trading day. */
    public int dailyLossesEach = 2;
    public int portfolioMaxPositions = 2, portfolioMaxGroup = 1, portfolioConsecutiveLosses = 2, portfolioCooldownMinutes = 30, portfolioMarkSeconds = 15, portfolioQuoteSeconds = 5;
    /* costs */
    public double brokerage = 20, brokeragePct = 0.05, cttPct = 0.01, exchangePct = 0.0021, stampPct = 0.002, sebiPct = 0.0001, gstPct = 18, slippageTicks = 1, maxSpreadPct = 0.15;
    /* the day */
    public int skipOpenMinutes = 15, lastEntryBeforeClose = 60, squareOffBeforeClose = 15, rollDays = 5;
    /* inventory reports */
    public int inventoryBefore = 30, inventoryAfter = 30;
    public String gasUrls = "https://ir.eia.gov/ngs/wngsr.json,https://ir.eia.gov/ngs/ngs.html", oilUrls = "https://ir.eia.gov/wpsr/psw00.csv,https://ir.eia.gov/wpsr/wpsr_html.json", gasDates = "", oilDates = "";
    /* the hour around the US market open */
    public String globalWindow = "auto";       // auto = around the real US open (20:00 IST in winter, 19:00 in summer); or a fixed "19:45-21:00"; or "off"
    public int globalBefore = 15, globalAfter = 60;
    public double globalMaxAtr = 2.0, globalMinVolume = 1.3, suddenAtr = 2.5, breakoutVolume = 1.5;
    /* buildup */
    public int buildupBars = 6, buildupAlertMinutes = 60, historyDays = 60;
    public double buildupPriceAtr = 0.75, buildupOiPct = 0.5, buildupVolume = 1.0;

    public CommodityConfig() { }

    @Autowired
    public CommodityConfig(Environment env) {
        var r = new Reader(env);
        enabled = r.yes("enabled", enabled); telegram = r.yes("telegram", telegram); mode = r.text("mode", mode).toLowerCase(Locale.ROOT); frame = r.whole("candle-minutes", frame) == 15 ? 15 : 5;
        strategy = r.text("strategy", strategy).toLowerCase(Locale.ROOT); crossWait = Math.max(1, r.whole("cross.max-candles", crossWait)); crossMinStopAtr = Math.max(0.1, r.num("cross.min-stop-atr", crossMinStopAtr));
        ema = Math.max(5, r.whole("ema.period", ema)); confirmBars = r.whole("ema.confirm-candles", confirmBars); sideBars = r.whole("ema.side-candles", sideBars); retestMaxBars = r.whole("ema.retest-max-candles", retestMaxBars);
        longRetest = r.yes("ema.long-needs-retest", longRetest); shortRetest = r.yes("ema.short-needs-retest", shortRetest); awayAtr = r.num("ema.away-atr", awayAtr); retestAtr = r.num("ema.retest-atr", retestAtr); maxStretchAtr = r.num("ema.max-stretch-atr", maxStretchAtr);
        minBody = r.num("confirm.min-body", minBody); minCloseAt = r.num("confirm.min-close", minCloseAt); minRsi = r.num("confirm.min-rsi", minRsi); minVolume = r.num("confirm.min-volume", minVolume); minLots = r.num("confirm.min-lots", minLots);
        fibBars = r.whole("fibonacci.candles", fibBars); fibMin = r.num("fibonacci.min", fibMin); fibMax = r.num("fibonacci.max", fibMax); minLegAtr = r.num("fibonacci.min-move-atr", minLegAtr); maxExtension = r.num("fibonacci.max-extension", maxExtension);
        structureBars = r.whole("stop.structure-candles", structureBars); bufferAtr = r.num("stop.buffer-atr", bufferAtr); minStopAtr = r.num("stop.min-atr", minStopAtr); maxStopAtr = r.num("stop.max-atr", maxStopAtr);
        targetR = Math.max(1.5, r.num("stop.target-r", targetR)); breakEvenR = r.num("stop.to-entry-at-r", breakEvenR); trailFromR = r.num("stop.trail-from-r", trailFromR); trailGapR = r.num("stop.trail-gap-r", trailGapR);
        minNetR = Math.max(0.8, r.num("risk.min-net-r", minNetR)); maxHoldingMinutes = Math.max(5, r.whole("day.max-holding-minutes", maxHoldingMinutes));
        maxRisk = r.num("risk.per-trade", maxRisk); dailyLoss = r.num("risk.daily-loss", dailyLoss); maxCostShare = r.num("risk.max-cost-share", maxCostShare); hitRateGoal = r.num("risk.win-rate-goal", hitRateGoal);
        maxTradesPerDay = r.whole("risk.trades-per-day", maxTradesPerDay); maxTradesEach = r.whole("risk.trades-per-commodity", maxTradesEach); coolOffMinutes = r.whole("risk.wait-after-loss-minutes", coolOffMinutes);
        portfolioCapital = r.num("portfolio.capital", portfolioCapital); portfolioOpenRisk = r.num("portfolio.max-open-risk", portfolioOpenRisk); portfolioMaxDrawdown = r.num("portfolio.max-drawdown", portfolioMaxDrawdown);
        portfolioMaxPositions = r.whole("portfolio.max-positions", portfolioMaxPositions); portfolioMaxGroup = r.whole("portfolio.max-same-group", portfolioMaxGroup); portfolioConsecutiveLosses = r.whole("portfolio.consecutive-losses", portfolioConsecutiveLosses); portfolioCooldownMinutes = r.whole("portfolio.cooldown-minutes", portfolioCooldownMinutes);
        portfolioInvalidationAtr = r.num("portfolio.invalidation-atr", portfolioInvalidationAtr); portfolioMarkSeconds = r.whole("portfolio.mark-max-age-seconds", portfolioMarkSeconds); portfolioQuoteSeconds = r.whole("portfolio.quote-max-age-seconds", portfolioQuoteSeconds); portfolioMaxDepthTicks = r.num("portfolio.max-depth-slippage-ticks", portfolioMaxDepthTicks);
        var each = new HashMap<String, Double>(); for (var s : CommoditySpec.ALL) { double v = r.num("risk.per-trade-" + s.id().toLowerCase(Locale.ROOT), 0); if (v > 0) each.put(s.id(), v); } maxRiskOf = Map.copyOf(each);
        brokerage = r.num("costs.brokerage", brokerage); brokeragePct = r.num("costs.brokerage-pct", brokeragePct); cttPct = r.num("costs.ctt-pct", cttPct); exchangePct = r.num("costs.exchange-pct", exchangePct); stampPct = r.num("costs.stamp-pct", stampPct); sebiPct = r.num("costs.sebi-pct", sebiPct); gstPct = r.num("costs.gst-pct", gstPct);
        slippageTicks = r.num("costs.slippage-ticks", slippageTicks); maxSpreadPct = r.num("costs.max-spread-pct", maxSpreadPct);
        skipOpenMinutes = r.whole("day.skip-open-minutes", skipOpenMinutes); lastEntryBeforeClose = r.whole("day.last-entry-before-close", lastEntryBeforeClose); squareOffBeforeClose = r.whole("day.square-off-before-close", squareOffBeforeClose); rollDays = r.whole("day.roll-days", rollDays);
        inventoryBefore = r.whole("inventory.before-minutes", inventoryBefore); inventoryAfter = r.whole("inventory.after-minutes", inventoryAfter); gasUrls = r.text("inventory.gas-urls", gasUrls); oilUrls = r.text("inventory.oil-urls", oilUrls); gasDates = r.text("inventory.gas-dates", gasDates); oilDates = r.text("inventory.oil-dates", oilDates);
        globalWindow = r.text("global.window", globalWindow); globalBefore = r.whole("global.before-minutes", globalBefore); globalAfter = r.whole("global.after-minutes", globalAfter); globalMaxAtr = r.num("global.max-atr", globalMaxAtr); globalMinVolume = r.num("global.min-volume", globalMinVolume); suddenAtr = r.num("global.sudden-atr", suddenAtr); breakoutVolume = r.num("global.breakout-volume", breakoutVolume);
        buildupBars = Math.max(1, r.whole("buildup.candles", buildupBars)); buildupPriceAtr = r.num("buildup.price-atr", buildupPriceAtr); buildupOiPct = r.num("buildup.oi-pct", buildupOiPct); buildupVolume = r.num("buildup.volume", buildupVolume); buildupAlertMinutes = r.whole("buildup.alert-minutes", buildupAlertMinutes);
        historyDays = Math.min(365, Math.max(10, r.whole("history-test.days", historyDays)));
        regimeBreakout = r.yes("regime.allow-breakout", regimeBreakout); regimeJumpy = r.yes("regime.allow-high-volatility", regimeJumpy); dailyLossesEach = Math.max(1, r.whole("portfolio.daily-losses-per-commodity", dailyLossesEach));
        var adx = new HashMap<String, Double>(); for (var s : CommoditySpec.ALL) { double v = r.num("lab." + s.id().toLowerCase(Locale.ROOT) + ".adx-trend", Regime.adxDefault(s.id())); adx.put(s.id(), v >= 10 && v <= 60 ? v : Regime.adxDefault(s.id())); } adxTrend = Map.copyOf(adx);
    }

    /** A strategy name that is not known stops new trades; no other strategy is taken in its place. */
    public boolean knownStrategy() { return CrossStrategy.RULES.contains(strategy); }
    public boolean paper() { return "paper".equals(mode); }
    public double riskLimit(String id) { return maxRiskOf.getOrDefault(id, maxRisk); }
    public double adx(String id) { return adxTrend.getOrDefault(id, Regime.adxDefault(id)); }
    RegimeGate.Policy regimePolicy() { return RegimeGate.Policy.conservative(regimeBreakout, regimeJumpy); }
    private static Map<String, Double> defaultsAdx() { var m = new HashMap<String, Double>(); for (var s : CommoditySpec.ALL) m.put(s.id(), Regime.adxDefault(s.id())); return Map.copyOf(m); }

    /** A value that cannot be read keeps the default, so a typing mistake never stops the app. */
    private record Reader(Environment env) {
        String text(String k, String d) { var v = env.getProperty("commodity." + k); return v == null || v.isBlank() ? d : v.trim(); }
        double num(String k, double d) { try { double v = Double.parseDouble(text(k, "" + d)); return Double.isFinite(v) && v >= 0 ? v : d; } catch (NumberFormatException e) { return d; } }
        int whole(String k, int d) { return (int) Math.round(num(k, d)); }
        boolean yes(String k, boolean d) { return Boolean.parseBoolean(text(k, "" + d)); }
    }
}
