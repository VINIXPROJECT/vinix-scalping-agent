package com.marketai.commodity;

import java.time.*;
import java.util.*;

/** Trading hours. MCX hours come from Upstox for each day; the US open comes from New York time and the New York Stock Exchange holiday list. */
public final class MarketHours {
    static final ZoneId IST = ZoneId.of("Asia/Kolkata"), NY = ZoneId.of("America/New_York");
    /** confirmed = Upstox gave the hours. open == null: closed all day. */
    public record Day(LocalDate date, Instant open, Instant close, boolean confirmed, String note) {
        boolean trading(Instant t) { return open != null && !t.isBefore(open) && t.isBefore(close); }
    }
    static final Set<LocalDate> US_CLOSED = new TreeSet<>(List.of(LocalDate.of(2026, 11, 26), LocalDate.of(2026, 12, 25), LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 18), LocalDate.of(2027, 2, 15), LocalDate.of(2027, 3, 26),
            LocalDate.of(2027, 5, 31), LocalDate.of(2027, 6, 18), LocalDate.of(2027, 7, 5), LocalDate.of(2027, 9, 6), LocalDate.of(2027, 11, 25), LocalDate.of(2027, 12, 24)));
    static final int US_KNOWN_TO = 2027;
    private MarketHours() { }

    /** Used only when Upstox cannot be asked: the usual Monday to Friday hours, with the earlier close so a trade is never held past the end. */
    static Day usual(LocalDate d) {
        if (d.getDayOfWeek().getValue() > 5) return new Day(d, null, null, false, "Weekend");
        return new Day(d, d.atTime(9, 0).atZone(IST).toInstant(), d.atTime(23, 30).atZone(IST).toInstant(), false, "Upstox did not give today's hours; using the usual ones");
    }
    /** The US stock market open on this day, or null when it is closed. */
    static Instant usOpen(LocalDate d) { return d.getDayOfWeek().getValue() > 5 || US_CLOSED.contains(d) ? null : d.atTime(9, 30).atZone(NY).toInstant(); }

    public record Window(Instant from, Instant to, String text) { boolean in(Instant t) { return from != null && !t.isBefore(from) && t.isBefore(to); } }

    static Window global(LocalDate d, CommodityConfig k) {
        var w = k.globalWindow.trim(); if (w.equalsIgnoreCase("off") || w.equalsIgnoreCase("false")) return new Window(null, null, "Switched off");
        if (w.matches("\\d{1,2}:\\d{2}-\\d{1,2}:\\d{2}")) try {
            var p = w.split("-"); var a = d.atTime(time(p[0])).atZone(IST).toInstant(); var b = d.atTime(time(p[1])).atZone(IST).toInstant(); if (b.isAfter(a)) return new Window(a, b, "Fixed time from your settings");
        } catch (DateTimeException e) { /* falls back to the real open */ }
        var open = usOpen(d); if (open == null) return new Window(null, null, d.getDayOfWeek().getValue() > 5 ? "Weekend" : "The US stock market is closed today");
        return new Window(open.minusSeconds(60L * k.globalBefore), open.plusSeconds(60L * k.globalAfter), "Around the US stock market open at " + open.atZone(IST).toLocalTime() + (d.getYear() > US_KNOWN_TO ? " (US holidays of this year are not in the app yet)" : ""));
    }
    private static LocalTime time(String s) { var p = s.split(":"); return LocalTime.of(Integer.parseInt(p[0]), Integer.parseInt(p[1])); }

    /** The extra filter in that window: no entry when candles are far bigger than normal, right after a jump, or without volume. */
    static Check filter(Series s, int i, Instant at, CommodityConfig k) {
        var w = global(at.atZone(IST).toLocalDate(), k); if (!w.in(at)) return Check.of("US market open", true, "Not in that window now");
        double wild = s.atrRatio(i), vr = s.volumeRatio(i); boolean jump = sudden(s, i, k), ok = !jump && wild <= k.globalMaxAtr && vr >= k.globalMinVolume;
        return Check.of("US market open", ok, ok ? "In the window; prices are calm enough" : jump ? "A sudden move just happened" : !(wild <= k.globalMaxAtr) ? String.format(Locale.ROOT, "Candles are %.1f times their normal size", wild) : String.format(Locale.ROOT, "Volume must be %.1f times the usual in this window", k.globalMinVolume));
    }
    static boolean sudden(Series s, int i, CommodityConfig k) { return i > 0 && s.atr[i - 1] > 0 && s.range(i) >= k.suddenAtr * s.atr[i - 1]; }
}
