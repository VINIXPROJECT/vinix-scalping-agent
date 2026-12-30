package com.marketai.commodity;

import java.time.Instant;
import java.util.*;

/** One paper trade with everything needed to explain it later. Saved as it is. */
public final class PaperTrade {
    public static final class StopMove { public Instant at; public double from, to; public String why; public StopMove() { } StopMove(Instant at, double from, double to, String why) { this.at = at; this.from = from; this.to = to; this.why = why; } }

    public String id, commodity, name, contractKey, contract, strategy, version, status = "OPEN", signalKey;
    /** Who said yes: OWN = the rules (your own agents), CLAUDE = Claude on top of the rules. null in older trades. */
    public String decidedBy, providerModel, opportunityId; public Long providerGeneration;
    public int side, lots = 1, frame; public String quantity; public double perPoint;
    public Instant signalAt, openedAt, closedAt, checkedTo;
    public double signalPrice, entry, initialStop, stop, target, risk, riskInr, plannedCosts, last, best;
    public boolean estimatedExit; public Double netR; public double mfeR, maeR;
    /* since the strategy lab (29 Dec 2026); empty on older trades */
    public String configId, family, instrument, regime, trail, exitRule, exitQuality, event, exitAsked, warning, model; public java.time.LocalDate expiry; public Double breakEvenAt, probability, expectedR; public Integer holdMinutes, daysToExpiry;
    public double marginInr, atr, slippageInr; public Boolean flowAgreed; public Map<String, Double> facts;
    public String portfolioVersion, marginSource; public Instant portfolioMarkAt, signalOrigin;
    public boolean stopAtEntry; public List<StopMove> stops = new ArrayList<>();
    public Double exit, grossInr, costsInr, netInr, r; public String exitReason;
    public List<Check> checks = List.of(); public String why, inventory, buildup; public Map<String, Double> fibonacci = Map.of();

    public boolean open() { return "OPEN".equals(status); }
    /** Rupees at this price, before costs. */
    public double gross(double price) { return side * (price - entry) * perPoint * lots; }
}
