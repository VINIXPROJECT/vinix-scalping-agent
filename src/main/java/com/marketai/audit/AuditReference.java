package com.marketai.audit;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Reference data the broker API does not provide:
 *  - events file (results dates, RBI, budget ...)      ./data/events.csv
 *  - fundamentals and auditor flags per stock           ./data/fundamentals.csv
 *  - NSE F&O securities-in-ban list (fetched daily)     audit.ban-list-url
 * plus the files NseReferenceFetcher generates in ./data/auto/. Manual rows win: a symbol in your
 * fundamentals.csv replaces the generated row; events from both files apply.
 * Files are re-read automatically when they change, so you can edit them while the app runs.
 */
@Service
public class AuditReference {
    private final Path eventsFile, fundamentalsFile, autoEvents, autoFundamentals;
    private final String banUrl;
    private List<Event> events = List.of();
    private String eventsStamp = "";
    private Map<String, Fundamentals> fundamentals = Map.of();
    private String fundamentalsStamp = "";
    private int autoEventCount, autoFundamentalCount;
    private volatile Set<String> banned;
    private volatile Instant banFetched = Instant.EPOCH, banNextTry = Instant.EPOCH;
    private volatile String banError = "";
    private final AtomicBoolean banPending = new AtomicBoolean();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final ExecutorService exec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "audit-ban-list");
        t.setDaemon(true);
        return t;
    });

    public AuditReference(@Value("${audit.events-file:./data/events.csv}") String eventsFile,
                          @Value("${audit.fundamentals-file:./data/fundamentals.csv}") String fundamentalsFile,
                          @Value("${audit.ban-list-url:https://nsearchives.nseindia.com/content/fo/fo_secban.csv}") String banUrl,
                          @Value("${audit.auto-dir:./data/auto}") String autoDir) {
        this.eventsFile = Path.of(eventsFile);
        this.fundamentalsFile = Path.of(fundamentalsFile);
        this.autoEvents = Path.of(autoDir, "events.csv");
        this.autoFundamentals = Path.of(autoDir, "fundamentals.csv");
        this.banUrl = banUrl;
    }

    public synchronized List<Event> events() { reload(); return events; }

    public synchronized Fundamentals fundamentals(String symbol) {
        reload();
        return symbol == null ? null : fundamentals.get(symbol.toUpperCase(Locale.ROOT));
    }

    public synchronized boolean fundamentalsLoaded() { reload(); return !fundamentals.isEmpty(); }

    private static long stamp(Path p) throws IOException { return Files.exists(p) ? Files.getLastModifiedTime(p).toMillis() : -1; }

    private static List<String> lines(Path p) throws IOException { return Files.exists(p) ? Files.readAllLines(p) : List.of(); }

    private void reload() {
        try {
            String e = stamp(autoEvents) + "/" + stamp(eventsFile);
            if (!e.equals(eventsStamp)) {
                var auto = EventCalendar.parse(lines(autoEvents));
                var all = new ArrayList<Event>(auto);
                all.addAll(EventCalendar.parse(lines(eventsFile)));
                events = List.copyOf(all);
                autoEventCount = auto.size();
                eventsStamp = e;
            }
            String f = stamp(autoFundamentals) + "/" + stamp(fundamentalsFile);
            if (!f.equals(fundamentalsStamp)) {
                var auto = Fundamentals.parse(lines(autoFundamentals));
                var all = new HashMap<String, Fundamentals>(auto);
                all.putAll(Fundamentals.parse(lines(fundamentalsFile)));
                fundamentals = Map.copyOf(all);
                autoFundamentalCount = auto.size();
                fundamentalsStamp = f;
            }
        } catch (IOException | RuntimeException ex) { /* keep previous data; a bad edit must not crash the scan */ }
    }

    /** Today's F&O ban list, or null if it could not be fetched (the audit then WARNs "unverified"). */
    public Set<String> banned() {
        Instant now = Instant.now();
        boolean fresh = Candles.day(banFetched).equals(Candles.day(now));
        if ((!fresh || banFetched.plus(Duration.ofHours(6)).isBefore(now)) && banNextTry.isBefore(now) && banPending.compareAndSet(false, true))
            exec.execute(this::fetchBan);
        return fresh ? banned : null;
    }

    private void fetchBan() {
        try {
            var req = HttpRequest.newBuilder(URI.create(banUrl)).timeout(Duration.ofSeconds(20))
                    .header("User-Agent", "Mozilla/5.0").GET().build();
            var res = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() != 200) throw new IllegalStateException("HTTP " + res.statusCode());
            banned = Set.copyOf(BanList.parse(res.body()));
            banFetched = Instant.now();
            banError = "";
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            banError = String.valueOf(e.getMessage());
            banNextTry = Instant.now().plus(Duration.ofMinutes(10));
        } finally {
            banPending.set(false);
        }
    }

    public synchronized Map<String, Object> status() {
        reload();
        var m = new LinkedHashMap<String, Object>();
        m.put("eventsFile", eventsFile.toAbsolutePath().toString());
        m.put("events", events.size());
        m.put("fundamentalsFile", fundamentalsFile.toAbsolutePath().toString());
        m.put("fundamentalsCompanies", fundamentals.size());
        m.put("generatedEvents", autoEventCount);
        m.put("generatedFundamentals", autoFundamentalCount);
        m.put("banListFetched", banFetched.equals(Instant.EPOCH) ? "never" : banFetched.toString());
        m.put("banListSize", banned == null ? 0 : banned.size());
        m.put("banListError", banError);
        return m;
    }
}
