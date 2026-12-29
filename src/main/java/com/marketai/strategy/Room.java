package com.marketai.strategy;

import java.util.Locale;

/**
 * The numbers behind "not enough room to the target", all in index points: where the trade would start, what it would risk, which level stands in its way and what that
 * leaves to gain. reward ends just before the level. fullTarget is where the same trade would aim without that level; null when this kind of trade has none. Pure; it decides nothing.
 */
public record Room(boolean put, double entry, double stop, double level, String levelName, double reward, double risk, double rr, double required, Double fullTarget) {
    public static Room of(boolean put, double entry, double stop, double level, String levelName, double reward, double required, double multiple) {
        double risk = Math.abs(entry - stop); if (!(entry > 0) || !(risk > 0) || !Double.isFinite(risk) || !Double.isFinite(level) || !Double.isFinite(reward)) return null;
        return new Room(put, entry, stop, level, levelName, Math.max(0, reward), risk, Math.max(0, reward) / risk, required, Double.isFinite(multiple) ? (Double) (entry + (put ? -1 : 1) * multiple * risk) : null);
    }
    /** Cut off, not rounded: 1.297 against 1.30 must not read as 1.30. */
    private static double cut(double v) { return Math.floor(v * 100 + 1e-9) / 100; }
    private static String f(String s, Object... a) { return String.format(Locale.ROOT, s, a); }

    public String line() { return f("not enough room: %.0f points to gain against %.0f at risk (%.2f, needs %.2f)", reward, risk, cut(rr), required); }
    /** For the notification: one fact a line. */
    public String lines() {
        return f("Reason: not enough room to the target%nEntry: %.2f%nStop-loss: %.2f%nNearest %s: %.2f (%s)%nPossible gain: %.1f points (ends just before that level)%nRisk: %.1f points%nActual R:R: %.2f%nRequired R:R: %.2f", entry, stop, put ? "support" : "resistance", level, levelName, reward, risk, cut(rr), required).replace("\r", "");
    }
}
