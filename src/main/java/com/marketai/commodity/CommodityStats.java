package com.marketai.commodity;

import java.util.*;

/** Results of finished trades, after costs. A trade that ends at the entry price is a small loss, because the costs are paid. */
public record CommodityStats(String name, int trades, int won, int lost, Double winPct, Double avgProfit, Double avgLoss, double netInr, double grossInr, double costsInr, double drawdownInr, Double profitFactor, Double perTradeInr, Double avgR, int targets, int atEntry, double goalPct, boolean goalMet) {
    static CommodityStats of(String name, List<PaperTrade> l, double goal) {
        int w = 0, x = 0, tg = 0, be = 0; double win = 0, loss = 0, gross = 0, cost = 0, eq = 0, top = 0, dd = 0, r = 0;
        for (var t : l.stream().filter(t -> !t.open() && !t.estimatedExit).sorted(Comparator.comparing((PaperTrade t) -> t.closedAt)).toList()) {
            double n = t.netInr; if (n > 0) { w++; win += n; } else { x++; loss -= n; } gross += t.grossInr; cost += t.costsInr; r += t.netR != null ? t.netR : t.riskInr > 0 ? t.netInr / t.riskInr : 0;
            eq += n; top = Math.max(top, eq); dd = Math.max(dd, top - eq); if ("Target reached".equals(t.exitReason)) tg++; if ("Back at the entry price".equals(t.exitReason)) be++;
        }
        int n = w + x; Double pct = n == 0 ? null : 100.0 * w / n;
        return new CommodityStats(name, n, w, x, pct, w == 0 ? null : win / w, x == 0 ? null : -loss / x, win - loss, gross, cost, dd, loss == 0 ? null : win / loss, n == 0 ? null : (win - loss) / n, n == 0 ? null : r / n, tg, be, goal, pct != null && pct >= goal);
    }
}
