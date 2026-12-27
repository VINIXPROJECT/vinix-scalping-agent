package com.marketai.audit;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Pure text helpers for NSE website data (dates, auditor announcements, result purposes). No I/O. */
public final class NseText {
    private NseText() {}

    private static final List<DateTimeFormatter> DATES = List.of(
            new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("d-MMM-uuuu").toFormatter(Locale.ENGLISH),
            new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("d MMM uuuu").toFormatter(Locale.ENGLISH),
            DateTimeFormatter.ISO_LOCAL_DATE,
            DateTimeFormatter.ofPattern("dd/MM/uuuu", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("dd-MM-uuuu", Locale.ENGLISH));

    /** Parses NSE dates such as "19-Dec-2026", "19-DEC-2026 18:30:00", "2026-12-19". Null if unparseable. */
    public static LocalDate date(String s) {
        if (s == null) return null;
        String t = s.trim();
        int sp = t.indexOf(' ');
        if (sp > 0 && t.length() > sp + 3 && Character.isDigit(t.charAt(sp + 1)) && t.charAt(sp + 3) == ':') t = t.substring(0, sp);
        if (t.length() >= 19 && t.charAt(10) == 'T') t = t.substring(0, 10);
        for (DateTimeFormatter f : DATES) {
            try { return LocalDate.parse(t, f); } catch (RuntimeException ignored) { }
        }
        return null;
    }

    private static final Pattern RESIGN = Pattern.compile(
            "(resign\\w*\\W+(\\w+\\W+){0,6}auditor|auditor\\w*\\W+(\\w+\\W+){0,6}resign)", Pattern.CASE_INSENSITIVE);
    private static final Pattern CHANGE = Pattern.compile(
            "((change|appoint|re-?appoint|cessation|removal)\\w*\\W+(\\w+\\W+){0,6}(statutory\\W+)?auditor|auditor\\w*\\W+(\\w+\\W+){0,4}(change|appoint|cessation|removal))", Pattern.CASE_INSENSITIVE);
    private static final Pattern NOT_STATUTORY = Pattern.compile("(secretarial|internal|cost)\\W+auditor", Pattern.CASE_INSENSITIVE);

    /** RESIGNED, CHANGED or "" for one announcement. Secretarial, internal and cost auditors are ignored. */
    public static String auditorEvent(String text) {
        if (text == null || text.isBlank()) return "";
        if (NOT_STATUTORY.matcher(text).find() && !text.toLowerCase(Locale.ROOT).contains("statutory")) return "";
        if (RESIGN.matcher(text).find()) return "RESIGNED";
        if (CHANGE.matcher(text).find()) return "CHANGED";
        return "";
    }

    /** True when a board-meeting purpose is about financial results. */
    public static boolean isResults(String purpose) {
        if (purpose == null) return false;
        String p = purpose.toLowerCase(Locale.ROOT);
        return p.contains("financial result") || p.contains("quarterly result") || p.contains("audited result")
                || p.contains("unaudited result") || p.equals("results");
    }

    /** Parses a number that may contain commas, spaces or a trailing %. Null if blank, "-" or invalid. */
    public static Double number(String s) {
        if (s == null) return null;
        String t = s.replace(",", "").replace("%", "").trim();
        if (t.isEmpty() || t.equals("-") || t.equalsIgnoreCase("null") || t.equalsIgnoreCase("NA")) return null;
        try { double v = Double.parseDouble(t); return Double.isFinite(v) ? v : null; } catch (NumberFormatException e) { return null; }
    }

    /** CSV-safe text: no commas or line breaks. */
    public static String clean(String s) {
        return s == null ? "" : s.replace(',', ';').replace('\n', ' ').replace('\r', ' ').trim();
    }
}
