package com.marketai.commodity;

import java.util.*;

/** What kind of market it is right now, from finished candles only. It decides which strategies may look for a trade; it opens nothing. */
public enum Regime {
    TREND_UP("Trending up"), TREND_DOWN("Trending down"), SIDEWAYS("Sideways"), HIGH_VOLATILITY("Very jumpy"), LOW_VOLATILITY("Very quiet"), BREAKOUT_TRANSITION("Breaking out"), UNKNOWN("Not known yet");
    public final String label;
    Regime(String label) { this.label = label; }
    /** The same market seen by a seller. */
    Regime mirror() { return this == TREND_UP ? TREND_DOWN : this == TREND_DOWN ? TREND_UP : this; }

    /** The ADX a trend needs when nothing is set: the same number for the main desk and the lab (commodity.lab.<id>.adx-trend changes both). */
    static double adxDefault(String id) { return "NATGAS".equals(id) ? 24 : 22; }

    /** adxTrend = how strong a trend must be (ADX). Jumpy and quiet compare the candle size with the last 200 candles. */
    static Regime read(Tech t, int i, double adxTrend) {
        if (i < Tech.WARM || !Double.isFinite(t.adx[i]) || !Double.isFinite(t.atrPct[i]) || !Double.isFinite(t.slope[i])) return UNKNOWN;
        double hi = -1e18, lo = 1e18; for (int j = i - 20; j < i; j++) { hi = Math.max(hi, t.s.h[j]); lo = Math.min(lo, t.s.l[j]); }
        boolean out = t.s.c[i] > hi || t.s.c[i] < lo;
        if (out && t.adx[i - 1] < adxTrend && t.adx[i] > t.adx[i - 3]) return BREAKOUT_TRANSITION;
        if (t.atrPct[i] >= 92) return HIGH_VOLATILITY;
        if (t.adx[i] >= adxTrend && t.crosses[i] <= 4) { if (t.slope[i] > 0.02 && t.s.c[i] > t.e50[i]) return TREND_UP; if (t.slope[i] < -0.02 && t.s.c[i] < t.e50[i]) return TREND_DOWN; }
        return t.atrPct[i] <= 8 ? LOW_VOLATILITY : SIDEWAYS;
    }
}
