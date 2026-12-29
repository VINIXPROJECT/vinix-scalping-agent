package com.marketai.commodity;

import java.time.*;
import java.util.*;

/**
 * The money rules around one paper account: capital, margin, open risk and commodities that move together. The main strategy has one account and every lab strategy has its own, so none can hide
 * behind another. Part of the risk engine: fixed rules, no model has a say here. Works on past and live trades alike: a trade counts as open from its entry to its exit.
 */
final class Account {
    private Account() { }
    static boolean openAt(PaperTrade t, Instant now) { return !t.openedAt.isAfter(now) && (t.closedAt == null || t.closedAt.isAfter(now)); }

    /** What one lot blocks. real = Upstox's own figure, or null. */
    static double margin(CommoditySpec s, LabConfig c, double price, Double real) { return fits(s, price, real) ? real : Math.abs(price) * s.perPoint() * c.tune.get(s.id()).marginPct; }
    /** A margin is a part of the contract's value. A figure below 2% or above all of it is for another quantity, so it is not used. */
    static boolean fits(CommoditySpec s, double price, Double real) { double value = Math.abs(price) * s.perPoint(); return real != null && real >= 0.02 * value && real <= value; }

    static List<Check> money(CommoditySpec s, LabConfig c, List<PaperTrade> trades, Instant now, int side, double newRisk, double margin) {
        double used = 0, risk = 0, done = 0; int same = 0; var group = c.tune.get(s.id()).group;
        for (var t : trades) { if (openAt(t, now)) { used += t.marginInr; risk += t.stopAtEntry ? t.plannedCosts : t.riskInr; if (t.side == side && c.tune.containsKey(t.commodity) && c.tune.get(t.commodity).group.equals(group)) same++; } else if (t.closedAt != null && !t.closedAt.isAfter(now) && t.netInr != null) done += t.netInr; }
        double free = c.capital + done - used; var l = new ArrayList<Check>();
        l.add(Check.of("Paper margin", margin > 0 && margin <= free, "Needs " + Risk.inr(margin) + ", free " + Risk.inr(Math.max(0, free)) + " of " + Risk.inr(c.capital + done)));
        l.add(Check.of("Risk of all open trades", risk + newRisk <= c.openRisk, Risk.inr(risk + newRisk) + " with this one (limit " + Risk.inr(c.openRisk) + ")"));
        l.add(Check.of("Commodities that move together", same < c.maxSameGroup, same + " open " + (side > 0 ? "buys" : "sells") + " in " + group + " (limit " + c.maxSameGroup + ")")); return l;
    }
}
