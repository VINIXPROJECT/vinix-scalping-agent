package com.marketai.audit;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Company snapshot supplied by YOU (the Upstox API has no financials or audit data).
 * CSV header: symbol,asOf,quarterPatCr,prevQuarterPatCr,yoyPatChangePct,auditorOpinion,auditorChange,promoterPledgePct,notes
 *   auditorOpinion  UNQUALIFIED | QUALIFIED | ADVERSE | DISCLAIMER   (blank = unknown)
 *   auditorChange   NONE | CHANGED | RESIGNED                         (blank = unknown)
 */
public record Fundamentals(String symbol, LocalDate asOf, Double quarterPat, Double prevQuarterPat,
                           Double yoyPatChangePct, String auditorOpinion, String auditorChange,
                           Double pledgePct, String notes) {

    public static Map<String, Fundamentals> parse(List<String> lines) {
        var out = new HashMap<String, Fundamentals>();
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#") || line.toLowerCase(Locale.ROOT).startsWith("symbol,")) continue;
            String[] p = line.split(",", 9);
            if (p.length < 2) continue;
            try {
                String sym = p[0].trim().toUpperCase(Locale.ROOT);
                out.put(sym, new Fundamentals(sym, LocalDate.parse(p[1].trim()), num(p, 2), num(p, 3), num(p, 4),
                        str(p, 5), str(p, 6), num(p, 7), p.length > 8 ? p[8].trim() : ""));
            } catch (RuntimeException ignored) { /* malformed line: skipped */ }
        }
        return out;
    }

    private static Double num(String[] p, int i) {
        if (i >= p.length || p[i].isBlank()) return null;
        return Double.valueOf(p[i].trim());
    }

    private static String str(String[] p, int i) {
        return i >= p.length ? "" : p[i].trim().toUpperCase(Locale.ROOT);
    }
}
