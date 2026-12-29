package com.marketai.commodity;

import java.util.*;
import java.util.function.Function;

/** Results of finished trades, after everything. R = times the money at risk when the trade was opened. Null = cannot be said. */
public record Metrics(int trades, int won, Double winPct, double netInr, double grossInr, double costsInr, double slippageInr, Double perTradeInr, Double profitFactor, double drawdownInr, double drawdownR, int losingRow, Double avgGrossR, Double avgNetR, Double avgMfeR, Double avgMaeR, int targets, int days) {
    static Metrics of(Collection<PaperTrade> all) {
        var l = all.stream().filter(t -> !t.open() && t.netInr != null).sorted(Comparator.comparing((PaperTrade t) -> t.closedAt)).toList(); int n = l.size(), w = 0, row = 0, worst = 0, tg = 0; double win = 0, loss = 0, g = 0, c = 0, sl = 0, eq = 0, top = 0, dd = 0, er = 0, tr = 0, dr = 0, gr = 0, nr = 0, mf = 0, ma = 0; var days = new HashSet<Long>();
        for (var t : l) {
            double x = t.netInr, r = t.riskInr > 0 ? x / t.riskInr : 0; if (x > 0) { w++; win += x; row = 0; } else { loss -= x; worst = Math.max(worst, ++row); } g += t.grossInr; c += t.costsInr; sl += t.slippageInr; eq += x; top = Math.max(top, eq); dd = Math.max(dd, top - eq); er += r; tr = Math.max(tr, er); dr = Math.max(dr, tr - er);
            gr += t.riskInr > 0 ? t.grossInr / t.riskInr : 0; nr += r; mf += t.mfeR; ma += t.maeR; if ("Target reached".equals(t.exitReason)) tg++; days.add(Tech.day(t.openedAt));
        }
        return new Metrics(n, w, n == 0 ? null : 100.0 * w / n, win - loss, g, c, sl, n == 0 ? null : (win - loss) / n, loss <= 0 ? null : win / loss, dd, dr, worst, n == 0 ? null : gr / n, n == 0 ? null : nr / n, n == 0 ? null : mf / n, n == 0 ? null : ma / n, tg, days.size());
    }
    static Map<String, Metrics> by(Collection<PaperTrade> all, Function<PaperTrade, String> key) { var m = new TreeMap<String, List<PaperTrade>>(); for (var t : all) m.computeIfAbsent(String.valueOf(key.apply(t)), x -> new ArrayList<>()).add(t); var out = new LinkedHashMap<String, Metrics>(); m.forEach((a, b) -> out.put(a, of(b))); return out; }
    static String expiryBand(PaperTrade t) { return t.daysToExpiry == null ? "Not known" : t.daysToExpiry <= 7 ? "Up to 7 days" : t.daysToExpiry <= 15 ? "8 to 15 days" : t.daysToExpiry <= 30 ? "16 to 30 days" : "Over 30 days"; }
    static double target(PaperTrade t) { return Plan.parse(t.configId).targetR(); }

    /** What a strategy must show before anyone should think about it. Passing proves nothing yet; it is a first screen. */
    List<String> missing(LabConfig c) {
        var l = new ArrayList<String>(); if (trades < 500) l.add(trades + " of 500 trades"); if (days < 30) l.add(days + " of 30 days"); if (!(netInr > 0)) l.add("no profit after costs"); if (trades > 0 && profitFactor != null && !(profitFactor > c.minProfitFactor)) l.add(String.format(Locale.ROOT, "profit factor %.2f, needs above %.1f", profitFactor, c.minProfitFactor)); if (drawdownR > c.maxDrawdownR) l.add(String.format(Locale.ROOT, "fell %.0f times the risk, limit %.0f", drawdownR, c.maxDrawdownR)); return l;
    }
}
