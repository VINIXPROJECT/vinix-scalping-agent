package com.marketai.strategy;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

/** Which expiry the regular option trades use: not today and not one that is too close (strategy.min-days-to-expiry, default 2 calendar days). */
public final class ExpiryChoice {
    private ExpiryChoice() { }

    /**
     * expiries: ISO dates, any order. With avoidExpiryDay the first expiry that is at least max(1, minDays) days away; if none is that far,
     * the first one that is after today; if there is only today's, today's. Without avoidExpiryDay the nearest, as before. Null when there are none.
     */
    public static String choose(List<String> expiries, LocalDate today, boolean avoidExpiryDay, int minDays) {
        var sorted = expiries.stream().distinct().sorted().toList();
        if (sorted.isEmpty()) return null;
        if (!avoidExpiryDay) return sorted.get(0);
        long need = Math.max(1, minDays);
        for (String e : sorted) if (ChronoUnit.DAYS.between(today, LocalDate.parse(e)) >= need) return e;
        for (String e : sorted) if (LocalDate.parse(e).isAfter(today)) return e;
        return sorted.get(0);
    }

    /** True when options of this underlying expire every week: two expiries from today on lie at most ten days apart (a holiday can move one). Bank Nifty and stocks have monthly ones only. */
    public static boolean weekly(List<String> expiries, LocalDate today) {
        var next = expiries.stream().distinct().map(LocalDate::parse).filter(e -> !e.isBefore(today)).sorted().toList();
        for (int i = 1; i < next.size(); i++) if (ChronoUnit.DAYS.between(next.get(i - 1), next.get(i)) <= 10) return true;
        return false;
    }
}
