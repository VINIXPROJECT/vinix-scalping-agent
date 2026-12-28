package com.marketai.strategy;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Locale;

/**
 * Limits for trades that are only followed on paper, so that one lot of an index option fits and its result counts. Only the code that follows a paper trade reads them, and only after the
 * real limits (MARKETAI_CAPITAL, MARKETAI_RISK) said no. The order code (ExecutionLedger, PaperController, RiskLimits) does not know them, so they can never make a real order bigger.
 */
@Component
public record PaperLimits(double capital, double risk) {
    public PaperLimits(@Value("${marketai.paper.capital:50000}") double capital, @Value("${marketai.paper.risk:1500}") double risk) {
        if (!(capital > 0) || !(risk > 0) || !Double.isFinite(capital) || !Double.isFinite(risk)) throw new IllegalArgumentException("Paper limits must be above zero");
        this.capital = capital; this.risk = risk;
    }

    /** Does one lot fit: what it costs, and what it loses at the stop? */
    public boolean fits(double entry, double lossPerLot, int lot) { return lot > 0 && entry > 0 && lossPerLot > 0 && entry * lot <= capital && lossPerLot <= risk; }

    /** refused: the plan the real limits turned down. The same trade with exactly one lot, or null when it is too big for the paper limits too or something else was wrong with it. Pure. */
    public TradePlanner.Plan oneLot(TradePlanner.Plan refused, OrbSetup.Signal s, OptionPicker.Candidate c, double tick, double stopBuffer, int minutes, int squareOffMinute, Instant now) {
        if (refused.ok() || !(refused.premiumStop() > 0) || refused.premiumStop() >= refused.entry()) return null;
        double loss = (refused.entry() - refused.premiumStop()) * c.lotSize(); if (!fits(refused.entry(), loss, c.lotSize())) return null;
        var p = TradePlanner.plan(s, c, tick, capital, loss * 1.001, stopBuffer, minutes, squareOffMinute, now); return p.ok() && p.lots() == 1 ? p : null;
    }
    public String note(String realReason) { return String.format(Locale.ROOT, "Fits the paper limits only (INR %.0f money, INR %.0f risk). Real limits: %s", capital, risk, realReason); }
}
