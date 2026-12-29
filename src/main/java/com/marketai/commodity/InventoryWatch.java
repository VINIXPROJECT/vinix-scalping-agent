package com.marketai.commodity;

import com.fasterxml.jackson.databind.*;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.*;

/**
 * Knows the last and the next report, and whether the new numbers are really out. New trades are held back from before the report until some time after it,
 * and for as long as the new numbers have not been seen (late, missing or still last week's). It never touches an open trade.
 */
@Component
public class InventoryWatch {
    public static final class Seen { public Instant release; public String how, value; public Instant at; }
    /** clear = new trades allowed. state: CLEAR, SOON, JUST_OUT, WAITING */
    public record State(String type, String name, boolean clear, String state, String text, Instant next, Instant last, boolean confirmed, String how, String value, boolean dateChecked) { }
    public interface Reader { String read(String url) throws Exception; }

    private final CommodityConfig k; private final InventoryCalendar calendar; private final Reader reader; private final ObjectMapper json = new ObjectMapper();
    private final Map<String, Seen> seen = new HashMap<>(); private final Map<String, Instant> tried = new HashMap<>(); private final Map<String, String> problem = new HashMap<>();

    @org.springframework.beans.factory.annotation.Autowired
    public InventoryWatch(CommodityConfig k) { this(k, web()); }
    InventoryWatch(CommodityConfig k, Reader r) { this.k = k; this.reader = r; this.calendar = new InventoryCalendar(k); }

    private static Reader web() {
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).followRedirects(HttpClient.Redirect.NORMAL).build();
        return u -> { var r = http.send(HttpRequest.newBuilder(URI.create(u)).timeout(Duration.ofSeconds(15)).header("User-Agent", "Mozilla/5.0 (VINIX paper trading)").GET().build(), HttpResponse.BodyHandlers.ofString()); if (r.statusCode() != 200) throw new IllegalStateException("answer " + r.statusCode()); return r.body(); };
    }
    static String name(String type) { return type.equals("gas") ? "US natural gas storage" : "US crude oil stocks"; }
    public InventoryCalendar calendar() { return calendar; }

    public synchronized State state(String type, Instant now) {
        Instant next = calendar.next(type, now), last = calendar.last(type, now); var s = seen.get(type); boolean known = s != null && last.equals(s.release), dates = next.atZone(MarketHours.NY).getYear() <= InventoryCalendar.KNOWN_TO;
        String st, text, n = name(type);
        if (!now.isBefore(next.minusSeconds(60L * k.inventoryBefore))) { st = "SOON"; text = n + " comes out at " + clock(next) + ". No new trades until the new numbers are confirmed."; }
        else if (now.isBefore(last.plusSeconds(60L * k.inventoryAfter))) { st = "JUST_OUT"; text = n + " came out at " + clock(last) + ". No new trades until " + clock(last.plusSeconds(60L * k.inventoryAfter)) + (known ? "." : ", and only when the new numbers are confirmed."); }
        else if (!known) { st = "WAITING"; text = n + " of " + day(last) + " is not confirmed yet: " + problem.getOrDefault(type, "not checked yet") + ". No new trades until it is."; }
        else { st = "CLEAR"; text = "Last report confirmed. Next one " + day(next) + " at " + clock(next) + "."; }
        return new State(type, n, st.equals("CLEAR"), st, text, next, last, known, known ? s.how : null, known ? s.value : null, dates);
    }

    /** For the history test, which cannot know whether a report was late: only the time around the report. */
    public Check window(String type, Instant t) {
        if (type.isEmpty()) return Check.of("Inventory report", true, "No weekly report for this one");
        boolean busy = !t.isBefore(calendar.next(type, t).minusSeconds(60L * k.inventoryBefore)) || t.isBefore(calendar.last(type, t).plusSeconds(60L * k.inventoryAfter));
        return Check.of("Inventory report", !busy, busy ? "Too close to a report" : "Not close to a report");
    }

    /** Looks for the new numbers when they should be out: every minute in the first half hour, then every ten minutes. Slow; call it outside any lock. */
    public void check(String type, Instant now) {
        Instant last; synchronized (this) {
            last = calendar.last(type, now); var s = seen.get(type); if (s != null && last.equals(s.release)) return;
            var t = tried.get(type); if (t != null && Duration.between(t, now).getSeconds() < (Duration.between(last, now).toMinutes() < 30 ? 55 : 600)) return; tried.put(type, now);
        }
        var week = InventoryCalendar.weekEnding(last); String why = null;
        for (var u : (type.equals("gas") ? k.gasUrls : k.oilUrls).split(",")) {
            if (u.isBlank()) continue;
            try {
                var body = reader.read(u.trim());
                if (InventoryCalendar.names(body, week)) { String v = null; try { v = value(type, body); } catch (Exception e) { /* the date is enough */ } confirm(type, last, "Read from eia.gov", v, now); return; }
                why = "the page still shows older numbers";
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
            catch (Exception e) { if (why == null) why = "eia.gov could not be read" + (e.getMessage() != null && e.getMessage().startsWith("answer ") ? " (" + e.getMessage() + ")" : ""); }
        }
        synchronized (this) { problem.put(type, why == null ? "no address is set" : why); }
    }
    /** The trader looked at the report himself. */
    public State confirmedByYou(String type, Instant now) { confirm(type, calendar.last(type, now), "Confirmed by you", null, now); return state(type, now); }
    private synchronized void confirm(String type, Instant release, String how, String value, Instant now) { var s = new Seen(); s.release = release; s.how = how; s.value = value; s.at = now; seen.put(type, s); problem.remove(type); }
    public synchronized Map<String, Seen> saved() { return new HashMap<>(seen); }
    public synchronized void restore(Map<String, Seen> m) { if (m != null) seen.putAll(m); }

    /** The headline number, when it can be found. Only shown, never used for a decision. */
    String value(String type, String body) throws Exception {
        if (type.equals("gas")) {
            int a = body.indexOf('{'); if (a < 0 || body.stripLeading().startsWith("<")) { var m = Pattern.compile("net (decrease|increase) of (\\d[\\d,]*) Bcf", Pattern.CASE_INSENSITIVE).matcher(body); return m.find() ? "Change " + (m.group(1).equalsIgnoreCase("decrease") ? "−" : "+") + m.group(2) + " billion cubic feet" : null; }
            for (JsonNode x : json.readTree(body.substring(a)).path("series")) if (x.path("name").asText().toLowerCase(Locale.ROOT).contains("lower 48")) {
                for (var f : List.of("net change", "net_change", "netChange")) if (x.has(f)) return "Change " + signed(x.path(f).asDouble()) + " billion cubic feet"; else if (x.path("calculated").has(f)) return "Change " + signed(x.path("calculated").path(f).asDouble()) + " billion cubic feet";
            }
            return null;
        }
        if (body.contains("WCESTUS1")) { // one row per week: release date, week, region, series, thousand barrels
            double a = Double.NaN, b = Double.NaN; for (var line : body.split("\\R")) { var c = line.split(","); if (c.length >= 5 && c[3].trim().equals("WCESTUS1")) { a = b; b = Double.parseDouble(c[4].trim()); } }
            return Double.isFinite(b - a) ? "Change " + signed((b - a) / 1000) + " million barrels" : null;
        }
        for (var line : body.split("\\R")) {
            var c = new ArrayList<String>(); var m = Pattern.compile("\"([^\"]*)\"|([^,]+)").matcher(line); while (m.find()) c.add(m.group(1) != null ? m.group(1) : m.group(2));
            if (c.size() >= 5 && c.stream().limit(2).anyMatch(x -> x.toLowerCase(Locale.ROOT).startsWith("commercial"))) { int q = 0; while (q < c.size() && !c.get(q).replace(",", "").matches("-?\\d+(\\.\\d+)?")) q++; if (q + 1 < c.size()) return "Change " + signed(Double.parseDouble(c.get(q).replace(",", "")) - Double.parseDouble(c.get(q + 1).replace(",", ""))) + " million barrels"; }
        }
        return null;
    }
    private static String signed(double v) { return (v < 0 ? "−" : "+") + String.format(Locale.ROOT, Math.abs(v) >= 20 ? "%.0f" : "%.1f", Math.abs(v)); }
    static String clock(Instant t) { return t.atZone(MarketHours.IST).format(DateTimeFormatter.ofPattern("HH:mm")); }
    static String day(Instant t) { return t.atZone(MarketHours.IST).format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)); }
}
