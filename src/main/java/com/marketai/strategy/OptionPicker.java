package com.marketai.strategy;

import java.time.LocalDate;
import java.util.*;

/**
 * Chooses the option that expresses a direction: matching side, nearest expiry that is not today
 * (unless allowed), absolute delta inside [minDelta, maxDelta] (closest to 0.5 wins), tight spread, open interest.
 */
public final class OptionPicker {
    private OptionPicker() {}

    public record Candidate(String key, String symbol, String type, LocalDate expiry, double strike, int lotSize,
                            double bid, double ask, double delta, long openInterest) {}

    public record Pick(Candidate chosen, String reason, Map<String, String> reasons) {}

    public static Pick pick(List<Candidate> all, OrbSetup.Dir dir, LocalDate today, double minDelta, double maxDelta,
                            double maxSpreadPct, boolean avoidExpiryDay) {
        var reasons = new LinkedHashMap<String, String>();
        var ok = new ArrayList<Candidate>();
        for (Candidate c : all) {
            String why;
            double d = Math.abs(c.delta());
            if (!c.type().equalsIgnoreCase(dir.name())) why = "Other side (" + c.type() + ")";
            else if (c.expiry() == null || c.expiry().isBefore(today)) why = "Expired";
            else if (avoidExpiryDay && c.expiry().equals(today)) why = "Expires today (avoided)";
            else if (!(c.bid() > 0) || c.ask() < c.bid()) why = "No valid bid/ask";
            else if ((c.ask() - c.bid()) / c.ask() * 100 > maxSpreadPct) why = String.format(Locale.ROOT, "Spread %.1f%% above %.1f%%", (c.ask() - c.bid()) / c.ask() * 100, maxSpreadPct);
            else if (c.openInterest() <= 0) why = "No open interest";
            else if (!(d > 0)) why = "No delta in the feed";
            else if (d < minDelta || d > maxDelta) why = String.format(Locale.ROOT, "Delta %.2f outside %.2f-%.2f", d, minDelta, maxDelta);
            else { why = "Suitable"; ok.add(c); }
            reasons.put(c.key(), why);
        }
        if (ok.isEmpty()) return new Pick(null, all.isEmpty() ? "No option quotes for this underlying yet" : "No option meets the delta, spread and expiry rules", reasons);
        ok.sort(Comparator.comparing(Candidate::expiry)
                .thenComparingDouble(c -> Math.abs(Math.abs(c.delta()) - 0.5))
                .thenComparingDouble(c -> (c.ask() - c.bid()) / c.ask()));
        Candidate best = ok.get(0);
        reasons.put(best.key(), "Chosen");
        return new Pick(best, "Chosen", reasons);
    }

    /**
     * Expiry-day calls: only a call that expires today, whose ask is between minPremium and maxPremium (so one lot can never
     * cost more than maxPremium x lot size), with a valid quote, open interest and a spread no wider than maxSpreadPct.
     * The most responsive one (highest delta) wins. There is no delta band: a premium this low is far from the money.
     */
    public static Pick pickExpiry(List<Candidate> all, LocalDate today, double minPremium, double maxPremium, double maxSpreadPct) {
        var reasons = new LinkedHashMap<String, String>();
        var ok = new ArrayList<Candidate>();
        for (Candidate c : all) {
            String why;
            if (!c.type().equalsIgnoreCase("CE")) why = "Other side (" + c.type() + ")";
            else if (c.expiry() == null || !c.expiry().equals(today)) why = "Does not expire today";
            else if (!(c.bid() > 0) || c.ask() < c.bid()) why = "No valid bid/ask";
            else if (c.ask() > maxPremium) why = String.format(Locale.ROOT, "Premium %.2f above the %.0f cap", c.ask(), maxPremium);
            else if (c.ask() < minPremium) why = String.format(Locale.ROOT, "Premium %.2f below %.0f (too thin)", c.ask(), minPremium);
            else if ((c.ask() - c.bid()) / c.ask() * 100 > maxSpreadPct) why = String.format(Locale.ROOT, "Spread %.1f%% above %.1f%%", (c.ask() - c.bid()) / c.ask() * 100, maxSpreadPct);
            else if (c.openInterest() <= 0) why = "No open interest";
            else { why = "Suitable"; ok.add(c); }
            reasons.put(c.key(), why);
        }
        if (ok.isEmpty()) return new Pick(null, "No call expiring today within the premium cap", reasons);
        ok.sort(Comparator.comparingDouble((Candidate c) -> -Math.abs(c.delta())).thenComparingDouble(c -> (c.ask() - c.bid()) / c.ask()));
        reasons.put(ok.get(0).key(), "Chosen");
        return new Pick(ok.get(0), "Chosen", reasons);
    }
}
