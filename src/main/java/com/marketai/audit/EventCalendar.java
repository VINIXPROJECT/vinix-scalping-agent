package com.marketai.audit;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * User-maintained event file. CSV columns: date,scope,type,severity,note
 *   date     yyyy-MM-dd
 *   scope    ALL | INDEX | STOCK | a symbol such as RELIANCE, NIFTY, BANKNIFTY, SENSEX
 *   type     RESULTS, RBI_POLICY, BUDGET, FOMC, CPI, ...
 *   severity BLOCK or WARN (optional; RESULTS defaults to BLOCK, everything else to WARN)
 * Lines starting with # and a header line starting with "date," are ignored.
 */
public final class EventCalendar {
    private EventCalendar() {}

    public static List<Event> parse(List<String> lines) {
        var out = new ArrayList<Event>();
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#") || line.toLowerCase(Locale.ROOT).startsWith("date,")) continue;
            String[] p = line.split(",", 5);
            if (p.length < 3) continue;
            try {
                LocalDate d = LocalDate.parse(p[0].trim());
                String scope = p[1].trim().toUpperCase(Locale.ROOT);
                String type = p[2].trim().toUpperCase(Locale.ROOT);
                String sev = p.length > 3 ? p[3].trim().toUpperCase(Locale.ROOT) : "";
                Status s = sev.equals("BLOCK") ? Status.BLOCK : sev.equals("WARN") ? Status.WARN
                        : type.equals("RESULTS") ? Status.BLOCK : Status.WARN;
                out.add(new Event(d, scope, type, s, p.length > 4 ? p[4].trim() : ""));
            } catch (RuntimeException ignored) { /* malformed line: skipped */ }
        }
        return out;
    }

    /** Events from today through today+lookaheadDays that apply to this underlying. */
    public static List<Event> applicable(List<Event> all, String underlyingSymbol, boolean index,
                                         LocalDate today, int lookaheadDays) {
        var out = new ArrayList<Event>();
        if (all == null) return out;
        String sym = underlyingSymbol == null ? "" : underlyingSymbol.toUpperCase(Locale.ROOT);
        for (Event e : all) {
            if (e.date().isBefore(today) || e.date().isAfter(today.plusDays(lookaheadDays))) continue;
            boolean match = e.scope().equals("ALL") || e.scope().equals(sym)
                    || (index && e.scope().equals("INDEX")) || (!index && e.scope().equals("STOCK"));
            if (match) out.add(e);
        }
        return out;
    }
}
