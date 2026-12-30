package com.marketai.commodity;

import java.time.*;
import java.util.*;

/** Money before the trade: what one lot can lose, what it costs, and whether the day still allows it. Always one lot. */
public final class Risk {
    static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private Risk() { }

    /** Both orders together, in rupees: brokerage, commodity transaction tax, exchange, stamp duty, SEBI fee and GST. */
    static double costs(CommoditySpec s, CommodityConfig k, double buy, double sell) {
        double b = Math.abs(buy) * s.perPoint(), a = Math.abs(sell) * s.perPoint(), fee = Math.min(k.brokerage, b * k.brokeragePct / 100) + Math.min(k.brokerage, a * k.brokeragePct / 100);
        double exch = (a + b) * k.exchangePct / 100, sebi = (a + b) * k.sebiPct / 100;
        return fee + exch + sebi + (fee + exch + sebi) * k.gstPct / 100 + a * k.cttPct / 100 + b * k.stampPct / 100;
    }
    /** What a stopped trade really loses: the price risk, the costs and one worse fill at the stop. */
    static double directionalCosts(CommoditySpec s, CommodityConfig k, int side, double entry, double exit) { return costs(s, k, side > 0 ? entry : exit, side > 0 ? exit : entry); }
    static double loss(CommoditySpec s, CommodityConfig k, int side, double entry, double stop) { double fill = stop - side * k.slippageTicks * s.tick(); return Math.abs(entry - fill) * s.perPoint() + directionalCosts(s, k, side, entry, fill); }

    static List<Check> trade(CommoditySpec s, CommodityConfig k, int side, double entry, double stop, double target) { return trade(s, k, side, entry, stop, target, k.targetR, k.minNetR); }
    static List<Check> trade(CommoditySpec s, CommodityConfig k, int side, double entry, double stop, double target, double targetR, double minNetR) {
        var l = new ArrayList<Check>(); double risk = side * (entry - stop), reward = side * (target - entry);
        l.add(Check.of("Stop is set", risk > 0, risk > 0 ? "Stop " + stop : "There is no valid stop"));
        l.add(Check.of("Reward against risk", risk > 0 && reward >= targetR * risk - s.tick() / 2, risk > 0 ? String.format(Locale.ROOT, "1 to %.1f before costs", reward / risk) : "Cannot be worked out"));
        double loss = loss(s, k, side, entry, stop), limit = k.riskLimit(s.id()), cost = directionalCosts(s, k, side, entry, stop);
        l.add(Check.of("Loss at the stop", loss <= limit, inr(loss) + " for one lot, limit " + inr(limit)));
        double netReward = reward * s.perPoint() - directionalCosts(s, k, side, entry, target);
        l.add(Check.of("Net reward against risk", loss > 0 && netReward / loss >= minNetR, String.format(Locale.ROOT, "%.2f net R (minimum %.2f)", netReward / loss, minNetR)));
        // All-in: brokerage and taxes plus the expected slippage at the stop. The spread is not added again: the entry price is already the buyer's or seller's price.
        double slip = k.slippageTicks * s.tick() * s.perPoint(), allIn = cost + slip, share = risk > 0 ? allIn / (risk * s.perPoint()) : 9;
        l.add(Check.of("Costs", share <= k.maxCostShare, inr(cost) + " charges and " + inr(slip) + " expected slippage at the stop" + String.format(Locale.ROOT, ", %.0f%% of the risk (limit %.0f%%)", share * 100, k.maxCostShare * 100)));
        return l;
    }

    /** The day and the open trades. The size never changes after a loss; a losing trade only brings a pause. */
    static List<Check> day(CommoditySpec s, CommodityConfig k, List<PaperTrade> all, Instant now, double newLoss) {
        var l = new ArrayList<Check>(); var today = now.atZone(IST).toLocalDate(); double net = 0, open = 0; int n = 0, each = 0; boolean busy = false, unknown = false; Instant lost = null;
        for (var t : all) {
            if(t.openedAt==null || !t.open()&&t.closedAt==null){unknown=true;continue;}
            if (Account.openAt(t, now)) { open += t.stopAtEntry ? t.plannedCosts : t.riskInr; if (t.commodity.equals(s.id())) busy = true; }
            else if (t.closedAt != null && !t.closedAt.isAfter(now) && t.closedAt.atZone(IST).toLocalDate().equals(today)) { if(t.netInr==null||!Double.isFinite(t.netInr)){unknown=true;continue;} net += t.netInr; if (t.commodity.equals(s.id()) && t.netInr < 0 && (lost == null || t.closedAt.isAfter(lost))) lost = t.closedAt; }
            if (t.openedAt.atZone(IST).toLocalDate().equals(today)) { n++; if (t.commodity.equals(s.id())) each++; }
        }
        if(unknown)l.add(Check.unknown("Account history","One or more trade outcomes or timestamps are unavailable"));
        l.add(Check.of("One lot, no open trade", !busy, busy ? "A trade in " + s.name() + " is already open" : "One lot of " + s.lot()));
        double left = k.dailyLoss + Math.min(0, net) - open;
        l.add(net <= -k.dailyLoss ? Check.of("Daily loss limit", false, "Reached: " + inr(-net) + " lost today. No new trades until tomorrow") : Check.of("Daily loss limit", newLoss <= left, inr(Math.max(0, left)) + " of " + inr(k.dailyLoss) + " left today" + (open > 0 ? " with the open trades counted" : "")));
        l.add(Check.of("Number of trades", n < k.maxTradesPerDay && each < k.maxTradesEach, n + " of " + k.maxTradesPerDay + " today, " + each + " of " + k.maxTradesEach + " in " + s.name()));
        long min = lost == null ? Long.MAX_VALUE : Duration.between(lost, now).toMinutes();
        l.add(Check.of("Pause after a loss", min >= k.coolOffMinutes, min >= k.coolOffMinutes ? "No recent loss here" : "Lost " + min + " minutes ago, waits " + k.coolOffMinutes));
        return l;
    }
    static String inr(double v) { return "₹" + String.format(Locale.ROOT, "%,d", Math.round(v)); }
}
