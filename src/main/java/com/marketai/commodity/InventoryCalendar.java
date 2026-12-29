package com.marketai.commodity;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * When the two weekly US reports come out. Gas storage: Thursday 10:30 in New York. Crude oil stocks: Wednesday 10:30.
 * Weeks with a US holiday differ; those dates are from the schedules on eia.gov (read on 28 Dec 2026, they run to the end of 2027). More can be added in application.yml.
 */
public final class InventoryCalendar {
    static final ZoneId NY = MarketHours.NY; static final int KNOWN_TO = 2027;
    /** usual day of the report in that week, then the real date and time */
    private static final String GAS = "2026-11-12=2026-11-13T10:30,2026-11-26=2026-11-25T12:00,2026-12-24=2026-12-23T12:00,2027-11-11=2027-11-10T12:00,2027-11-25=2027-11-24T12:00",
            OIL = "2026-11-11=2026-11-12T12:00,2027-01-20=2027-01-21T12:00,2027-02-17=2027-02-18T12:00,2027-06-02=2027-06-03T12:00,2027-07-07=2027-07-08T12:00,2027-09-08=2027-09-09T12:00,2027-10-13=2027-10-14T12:00";
    private final Map<LocalDate, LocalDateTime> gas = parse(GAS), oil = parse(OIL);

    public InventoryCalendar(CommodityConfig k) { gas.putAll(parse(k.gasDates)); oil.putAll(parse(k.oilDates)); }

    static Map<LocalDate, LocalDateTime> parse(String s) {
        var m = new HashMap<LocalDate, LocalDateTime>(); if (s == null) return m;
        for (var x : s.split(",")) try { var p = x.trim().split("="); if (p.length == 2) m.put(LocalDate.parse(p[0].trim()), LocalDateTime.parse(p[1].trim())); } catch (DateTimeException e) { /* a wrong entry is left out */ }
        return m;
    }
    private Instant inWeek(String type, LocalDate day) {
        var usual = day.with(java.time.temporal.TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusDays(type.equals("gas") ? 3 : 2);
        return (type.equals("gas") ? gas : oil).getOrDefault(usual, usual.atTime(10, 30)).atZone(NY).toInstant();
    }
    public Instant last(String type, Instant now) { var d = now.atZone(NY).toLocalDate(); for (int w = 0; w < 3; w++) { var t = inWeek(type, d.minusWeeks(w)); if (!t.isAfter(now)) return t; } throw new IllegalStateException("No report date"); }
    public Instant next(String type, Instant now) { var d = now.atZone(NY).toLocalDate(); for (int w = 0; w < 3; w++) { var t = inWeek(type, d.plusWeeks(w)); if (t.isAfter(now)) return t; } throw new IllegalStateException("No report date"); }
    /** The report counts what was in store on the Friday before. */
    static LocalDate weekEnding(Instant release) { var d = release.atZone(NY).toLocalDate().minusDays(4); while (d.getDayOfWeek() != DayOfWeek.FRIDAY) d = d.minusDays(1); return d; }

    /** Does the page or file name this date? The three ways the agency writes dates are tried. */
    static boolean names(String text, LocalDate d) {
        if (text == null) return false; String t = text.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        for (var f : List.of("yyyy-MM-dd", "yyyy-MMM-dd", "yyyy-MMM-d", "M/d/yy", "MM/dd/yy", "M/d/yyyy", "MM/dd/yyyy", "MMMM d, yyyy", "MMM d, yyyy", "MMM. d, yyyy", "MMMM dd, yyyy")) {
            var x = java.util.regex.Pattern.compile("(?<![\\d/])" + java.util.regex.Pattern.quote(d.format(DateTimeFormatter.ofPattern(f, Locale.US)).toLowerCase(Locale.ROOT)) + "(?![\\d/])"); if (x.matcher(t).find()) return true;
        }
        return false;
    }
}
