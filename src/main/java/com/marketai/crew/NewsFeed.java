package com.marketai.crew;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Headlines for the news analyst, read from public RSS feeds (set news.feeds to change them, news.enabled=false to switch off).
 * They are fetched from this computer, cached for ten minutes and never block a trade: a feed that fails is simply skipped.
 * Headlines are only given to the AI as text to read; they never change a number in the app.
 */
@Service
public class NewsFeed {
    public record Item(String title, Instant at, String source) {}

    static final Duration TTL = Duration.ofMinutes(10);
    static final Duration MAX_AGE = Duration.ofHours(36);
    private static final Set<String> MARKET_WORDS = Set.of("market", "sensex", "nifty", "rbi", "fed ", "inflation", "crude", "rupee", "fii", "dii", "gdp", "rate cut", "rate hike", "budget", "tariff", "war", "global");

    private final List<String> feeds;
    private final boolean enabled;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NORMAL).build();
    private final Map<String, List<Item>> cache = new LinkedHashMap<>();
    private final Map<String, String> health = new LinkedHashMap<>();
    private Instant fetchedAt = Instant.EPOCH;

    public NewsFeed(@Value("${news.enabled:true}") boolean enabled,
                    @Value("${news.feeds:https://economictimes.indiatimes.com/markets/rssfeeds/1977021501.cms,https://www.moneycontrol.com/rss/marketreports.xml,https://news.google.com/rss/search?q=NIFTY+OR+SENSEX+OR+BANKNIFTY+when:1d&hl=en-IN&gl=IN&ceid=IN:en}") String feeds) {
        this.enabled = enabled;
        var l = new ArrayList<String>();
        for (String f : feeds.split(",(?=https?://)")) if (!f.isBlank()) l.add(f.trim());
        this.feeds = List.copyOf(l);
    }

    public boolean enabled() { return enabled; }

    public synchronized Map<String, Object> status() {
        var m = new LinkedHashMap<String, Object>();
        m.put("enabled", enabled);
        m.put("feeds", health.isEmpty() ? "Not fetched yet" : health);
        m.put("headlines", cache.values().stream().mapToInt(List::size).sum());
        m.put("fetchedAt", fetchedAt.equals(Instant.EPOCH) ? null : fetchedAt.toString());
        return m;
    }

    /** Up to max headlines about this underlying first, then general market ones, newest first, each with its age. Empty when nothing could be read. */
    public List<String> headlinesFor(String underlying, int max) {
        if (!enabled) return List.of();
        refresh();
        List<Item> all;
        synchronized (this) { all = new ArrayList<>(); cache.values().forEach(all::addAll); }
        return pick(all, underlying, max, Instant.now());
    }

    /** Reads the feeds in the background so a scan never waits for the network. */
    @org.springframework.scheduling.annotation.Scheduled(initialDelay = 20_000, fixedDelay = 300_000)
    public void warm() { if (enabled) refresh(); }

    private void refresh() {
        synchronized (this) { if (Duration.between(fetchedAt, Instant.now()).compareTo(TTL) < 0) return; fetchedAt = Instant.now(); }
        for (String url : feeds) {
            String host = URI.create(url).getHost();
            try {
                var res = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(8)).header("User-Agent", "Mozilla/5.0 VINIX").build(), HttpResponse.BodyHandlers.ofByteArray());
                if (res.statusCode() / 100 != 2) throw new IllegalStateException("HTTP " + res.statusCode());
                var items = parse(new String(res.body(), StandardCharsets.UTF_8), host);
                synchronized (this) { cache.put(url, items); health.put(host, "ok, " + items.size() + " headlines"); }
            } catch (Exception e) {
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                synchronized (this) { health.put(host, "failed: " + String.valueOf(e.getMessage())); }
            }
        }
    }

    /** RSS 2.0 items (title and publish date). Anything that does not parse gives an empty list. */
    static List<Item> parse(String xml, String source) {
        var out = new ArrayList<Item>();
        try {
            var f = DocumentBuilderFactory.newInstance();
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setXIncludeAware(false);
            var doc = f.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
            NodeList items = doc.getElementsByTagName("item");
            for (int i = 0; i < items.getLength(); i++) {
                var e = (Element) items.item(i);
                String title = text(e, "title");
                if (title.isEmpty()) continue;
                Instant at = null;
                try { at = ZonedDateTime.parse(text(e, "pubDate"), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant(); } catch (RuntimeException ignored) { }
                out.add(new Item(title, at, source));
            }
        } catch (Exception ignored) { }
        return out;
    }

    private static String text(Element e, String tag) {
        NodeList n = e.getElementsByTagName(tag);
        return n.getLength() == 0 ? "" : n.item(0).getTextContent().replaceAll("\\s+", " ").trim();
    }

    static List<String> keywordsFor(String underlying) {
        String u = underlying == null ? "" : underlying.toUpperCase(Locale.ROOT).trim();
        if (u.equals("NIFTY") || u.equals("NIFTY 50")) return List.of("nifty 50", "nifty", "sensex");
        if (u.equals("BANKNIFTY") || u.equals("NIFTY BANK")) return List.of("bank nifty", "banknifty", "nifty bank", "banking", "rbi");
        if (u.equals("SENSEX")) return List.of("sensex", "nifty");
        return u.isEmpty() ? List.of() : List.of(u.toLowerCase(Locale.ROOT));
    }

    /** Pure: recent items, about the underlying first, then general market news; titles de-duplicated; newest first within each group. */
    static List<String> pick(List<Item> all, String underlying, int max, Instant now) {
        var keys = keywordsFor(underlying);
        var recent = new ArrayList<Item>();
        for (Item i : all) if (i.at() == null || Duration.between(i.at(), now).compareTo(MAX_AGE) <= 0) recent.add(i);
        recent.sort(Comparator.comparing((Item i) -> i.at() == null ? Instant.EPOCH : i.at()).reversed());
        var seen = new HashSet<String>();
        var own = new ArrayList<String>();
        var general = new ArrayList<String>();
        for (Item i : recent) {
            String t = i.title().toLowerCase(Locale.ROOT);
            if (!seen.add(t.replaceAll("[^a-z0-9]", ""))) continue;
            String line = i.title() + " (" + age(i.at(), now) + ", " + i.source() + ")";
            if (keys.stream().anyMatch(t::contains)) own.add(line);
            else if (MARKET_WORDS.stream().anyMatch(t::contains)) general.add(line);
        }
        var out = new ArrayList<String>(own);
        out.addAll(general);
        return out.size() <= max ? out : out.subList(0, max);
    }

    static String age(Instant at, Instant now) {
        if (at == null) return "time unknown";
        long m = Duration.between(at, now).toMinutes();
        return m < 60 ? Math.max(m, 0) + " min ago" : m / 60 + " h ago";
    }
}
