package com.marketai.luck;

import java.time.Instant;
import java.util.List;

/** One paper trade of Luck, from the pretended order to the pretended sale. Prices are option prices. quality: CHECKED = bought and sold at prices that stood in the order book; UNSURE = no usable price for the exit, so it is not counted. */
public class LuckTrade {
    public String id, symbol, underlying, option, name, status, exitReason, quality, version, market; public boolean call; public int lot, quantity, exitTries;
    public Instant signalAt, openedAt, closedAt; public double signalAsk, entry, stop, target, risk, best, worst, last, exit, exitBid, future, delta, expected, breakeven;
    public double grossInr, costsInr, netInr, riskInr, slippageInr; public Double after1, after5, afterIndex5;
    public List<LuckEngine.Check> checks = List.of();
    public boolean open() { return "OPEN".equals(status); }
    public boolean counted() { return "CLOSED".equals(status) && "CHECKED".equals(quality); }
}
