package com.marketai.commodity;

import java.util.Locale;

/** Price and open interest together. New positions with a rising price = long buildup, with a falling price = short buildup. It informs; it never opens a trade. */
public record Buildup(String kind, int side, double priceMove, Double oiPct, double volumeRatio, boolean clear, String text) {
    static Buildup read(Series s, int i, CommodityConfig k) {
        int f = i - k.buildupBars; if (f < 1 || !(s.atr[i] > 0)) return new Buildup("Not known yet", 0, 0, null, Double.NaN, false, "Not enough candles yet");
        double move = s.c[i] - s.c[f], vol = 0; int n = 0; for (int j = f + 1; j <= i; j++) if (Double.isFinite(s.volumeRatio(j))) { vol += s.volumeRatio(j); n++; }
        double vr = n == 0 ? Double.NaN : vol / n;
        if (!(s.oi[f] > 0) || !(s.oi[i] > 0)) return new Buildup("Not known yet", 0, move, null, vr, false, "Open interest is missing");
        double oi = (s.oi[i] / s.oi[f] - 1) * 100; boolean moved = Math.abs(move) >= k.buildupPriceAtr * s.atr[i], changed = Math.abs(oi) >= k.buildupOiPct;
        if (!moved || !changed) return new Buildup("Nothing clear", 0, move, oi, vr, false, !moved ? "Price has hardly moved" : "Open interest has hardly changed");
        boolean up = move > 0, more = oi > 0, loud = vr >= k.buildupVolume; String kind = more ? up ? "Long buildup" : "Short buildup" : up ? "Short covering" : "Long unwinding";
        return new Buildup(kind, more ? up ? 1 : -1 : 0, move, oi, vr, more && loud,
                (more ? up ? "New buyers are coming in" : "New sellers are coming in" : up ? "Sellers are closing, not new buying" : "Buyers are closing, not new selling") + (more && !loud ? ", but volume does not support it" : "") + String.format(Locale.ROOT, " (open interest %+.1f%%)", oi));
    }
}
