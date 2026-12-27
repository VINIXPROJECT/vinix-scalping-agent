package com.marketai.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.controller.NseOptionsController;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Pulls reference data from the NSE website into data/auto/events.csv and data/auto/fundamentals.csv:
 *   - trading holidays (BLOCK)                       /api/holiday-master?type=trading
 *   - results dates of F&O stocks (BLOCK on the day)  /api/event-calendar, /api/corporate-board-meetings
 *   - promoter pledge %                              /api/corporate-pledgedata
 *   - quarterly profit, previous quarter, YoY        /api/results-comparision?symbol=...
 *   - statutory auditor resigned / changed           /api/corporate-announcements (last 120 days)
 * Runs on its own thread after startup and at 07:35 and 19:35 IST. Manual rows in data/events.csv and
 * data/fundamentals.csv always override these files. A source that fails or changes shape is skipped
 * and reported in /api/v1/audit/reference; missing data makes the audit WARN, never PASS.
 * These are unofficial website endpoints, not an API: NSE can change or block them without notice.
 */
@Service
public class NseReferenceFetcher {
    private static final DateTimeFormatter DMY = DateTimeFormatter.ofPattern("dd-MM-uuuu");
    private final ObjectMapper mapper;
    private final NseOptionsController catalog;
    private final boolean enabled;
    private final Path dir;
    private final int lookbackDays;
    private final long throttleMs;
    private final ExecutorService exec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "nse-reference");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean running = new AtomicBoolean();
    private volatile Instant lastSuccess = Instant.EPOCH, lastRun = Instant.EPOCH;
    private volatile Map<String, String> sources = new LinkedHashMap<>();
    private volatile Map<String, Object> summary = Map.of();

    public NseReferenceFetcher(ObjectMapper mapper, NseOptionsController catalog,
                               @Value("${audit.nse.enabled:true}") boolean enabled,
                               @Value("${audit.auto-dir:./data/auto}") String dir,
                               @Value("${audit.nse.announcement-lookback-days:120}") int lookbackDays,
                               @Value("${audit.nse.throttle-ms:1200}") long throttleMs) {
        this.mapper = mapper;
        this.catalog = catalog;
        this.enabled = enabled;
        this.dir = Path.of(dir);
        this.lookbackDays = lookbackDays;
        this.throttleMs = throttleMs;
    }

    /** Hourly check; refreshes when the last good run is older than 12 h, and always after 07:30 and 19:30 IST once. */
    @Scheduled(initialDelay = 60_000, fixedDelay = 3_600_000)
    public void maybeRefresh() {
        if (!enabled) return;
        var now = ZonedDateTime.now(Candles.IST);
        var lastIst = lastSuccess.atZone(Candles.IST);
        boolean stale = lastSuccess.plus(Duration.ofHours(12)).isBefore(Instant.now());
        boolean morning = now.getHour() >= 7 && (lastIst.toLocalDate().isBefore(now.toLocalDate()) || lastIst.getHour() < 7);
        boolean evening = now.getHour() >= 19 && lastIst.toLocalDate().equals(now.toLocalDate()) && lastIst.getHour() < 19;
        if (stale || morning || evening) refresh();
    }

    /** Starts a refresh in the background. Returns false if one is already running. */
    public boolean refresh() {
        if (!running.compareAndSet(false, true)) return false;
        exec.execute(() -> { try { run(); } finally { running.set(false); } });
        return true;
    }

    public Map<String, Object> status() {
        var m = new LinkedHashMap<String, Object>();
        m.put("enabled", enabled);
        m.put("running", running.get());
        m.put("lastRun", lastRun.equals(Instant.EPOCH) ? "never" : lastRun.toString());
        m.put("lastSuccess", lastSuccess.equals(Instant.EPOCH) ? "never" : lastSuccess.toString());
        m.put("outputDir", dir.toAbsolutePath().toString());
        m.put("sources", sources);
        m.put("summary", summary);
        return m;
    }

    private void run() {
        lastRun = Instant.now();
        var src = new LinkedHashMap<String, String>();
        sources = src;
        var nse = new NseClient(mapper, throttleMs);
        LocalDate today = LocalDate.now(Candles.IST);
        Set<String> fno = new TreeSet<>();
        try {
            for (var c : catalog.catalog()) if (c.underlying().startsWith("NSE_EQ|")) fno.add(c.symbol().toUpperCase(Locale.ROOT));
            src.put("fno-symbols", "OK " + fno.size());
        } catch (Exception e) { src.put("fno-symbols", "FAILED " + e.getMessage()); }

        var events = new ArrayList<String>();
        // 1. holidays
        try {
            JsonNode h = nse.get("/api/holiday-master?type=trading");
            int n = 0;
            for (String seg : List.of("FO", "CM")) {
                for (JsonNode r : h.path(seg)) {
                    LocalDate d = NseText.date(text(r, "tradingDate", "date"));
                    if (d == null || d.isBefore(today.minusDays(1))) continue;
                    events.add(d + ",ALL,HOLIDAY,BLOCK," + NseText.clean(text(r, "description", "desc")) + " (NSE " + seg + ")");
                    n++;
                }
                if (n > 0) break; // FO list found; CM only as fallback
            }
            src.put("holidays", n > 0 ? "OK " + n : "EMPTY or format changed");
        } catch (Exception e) { src.put("holidays", "FAILED " + e.getMessage()); }

        // 2. results dates
        var seen = new HashSet<String>();
        int results = 0;
        for (String path : List.of("/api/event-calendar", "/api/corporate-board-meetings?index=equities")) {
            try {
                JsonNode arr = rows(nse.get(path));
                int before = results;
                for (JsonNode r : arr) {
                    String sym = text(r, "symbol", "bm_symbol").toUpperCase(Locale.ROOT);
                    String purpose = text(r, "purpose", "bm_purpose") + " " + text(r, "bm_desc", "desc");
                    LocalDate d = NseText.date(text(r, "date", "bm_date", "meetingDate"));
                    if (sym.isEmpty() || d == null || d.isBefore(today) || !NseText.isResults(purpose)) continue;
                    if (!fno.isEmpty() && !fno.contains(sym)) continue;
                    if (!seen.add(sym + d)) continue;
                    events.add(d + "," + sym + ",RESULTS,,board meeting: " + NseText.clean(text(r, "purpose", "bm_purpose")));
                    results++;
                }
                src.put("results-dates " + path, "OK " + (results - before) + " new F&O results dates from " + arr.size() + " rows");
            } catch (Exception e) { src.put("results-dates " + path, "FAILED " + e.getMessage()); }
        }

        // 3. promoter pledge (bulk)
        var pledge = new HashMap<String, Double>();
        try {
            for (JsonNode r : rows(nse.get("/api/corporate-pledgedata?index=equities"))) {
                String sym = text(r, "symbol", "sym").toUpperCase(Locale.ROOT);
                Double p = NseText.number(text(r, "percPromoterShares", "per3", "percSharesPledged", "promoterPledgePerc"));
                if (!sym.isEmpty() && p != null && p >= 0 && p <= 100) pledge.put(sym, p);
            }
            src.put("pledge", pledge.isEmpty() ? "EMPTY or format changed (no symbol/percentage fields found)" : "OK " + pledge.size());
        } catch (Exception e) { src.put("pledge", "FAILED " + e.getMessage()); }

        // 4. auditor announcements (bulk, 7-day windows)
        var auditor = new HashMap<String, String>();
        boolean auditorComplete = true;
        int scanned = 0;
        for (LocalDate to = today; to.isAfter(today.minusDays(lookbackDays)); to = to.minusDays(7)) {
            LocalDate from = to.minusDays(6);
            try {
                for (JsonNode r : rows(nse.get("/api/corporate-announcements?index=equities&from_date=" + DMY.format(from) + "&to_date=" + DMY.format(to)))) {
                    scanned++;
                    String sym = text(r, "symbol").toUpperCase(Locale.ROOT);
                    if (sym.isEmpty() || (!fno.isEmpty() && !fno.contains(sym))) continue;
                    String ev = NseText.auditorEvent(text(r, "desc") + " " + text(r, "attchmntText", "subject"));
                    if (ev.isEmpty()) continue;
                    if (ev.equals("RESIGNED") || !"RESIGNED".equals(auditor.get(sym))) auditor.put(sym, ev);
                }
            } catch (Exception e) { auditorComplete = false; src.put("auditor " + from, "FAILED " + e.getMessage()); }
        }
        src.put("auditor", (auditorComplete && scanned > 0 ? "OK " : "INCOMPLETE ") + scanned + " announcements scanned, " + auditor.size() + " F&O stocks flagged");
        if (scanned == 0) auditorComplete = false;

        // 5. quarterly results per F&O stock
        var fundamentals = new ArrayList<String>();
        int ok = 0, failed = 0;
        for (String sym : fno) {
            String q = "", pq = "", yoy = "", asOf = "";
            try {
                var res = quarterly(rows(nse.get("/api/results-comparision?symbol=" + java.net.URLEncoder.encode(sym, java.nio.charset.StandardCharsets.UTF_8))));
                if (res != null) { q = fmt(res[1]); pq = fmt(res[2]); yoy = fmt(res[3]); asOf = LocalDate.ofEpochDay((long) res[0]).toString(); ok++; }
            } catch (Exception e) { failed++; }
            Double p = pledge.get(sym);
            String change = auditor.getOrDefault(sym, auditorComplete ? "NONE" : "");
            if (asOf.isEmpty() && p == null && change.isEmpty()) continue;
            fundamentals.add(String.join(",", sym, asOf.isEmpty() ? today.toString() : asOf, q, pq, yoy, "", change, p == null ? "" : fmt(p),
                    "auto NSE " + today + (asOf.isEmpty() ? " (no results data)" : "") + "; profit in NSE reported units"));
        }
        src.put("quarterly-results", "OK " + ok + ", failed " + failed + " of " + fno.size());

        try {
            Files.createDirectories(dir);
            write(dir.resolve("events.csv"), "date,scope,type,severity,note", events);
            write(dir.resolve("fundamentals.csv"), "symbol,asOf,quarterPatCr,prevQuarterPatCr,yoyPatChangePct,auditorOpinion,auditorChange,promoterPledgePct,notes", fundamentals);
            summary = Map.of("events", events.size(), "fundamentals", fundamentals.size(), "pledge", pledge.size(), "auditorFlags", auditor.size(), "results", ok);
            if (events.size() + fundamentals.size() > 0) lastSuccess = Instant.now();
        } catch (Exception e) { src.put("write", "FAILED " + e.getMessage()); }
    }

    /** From results-comparision rows: [epochDay of latest period, latest PAT, previous PAT, YoY %] or null. */
    double[] quarterly(JsonNode arr) {
        var rows = new ArrayList<double[]>();
        for (JsonNode r : arr) {
            LocalDate d = NseText.date(text(r, "re_to_dt", "toDate", "to_date", "period"));
            Double pat = NseText.number(text(r, "re_net_profit", "re_pro_loss_aft_tax", "netProfit", "profitAfterTax", "re_proloss_ord_act"));
            if (d != null && pat != null) rows.add(new double[]{d.toEpochDay(), pat});
        }
        if (rows.isEmpty()) return null;
        rows.sort((a, b) -> Double.compare(b[0], a[0]));
        double latestDay = rows.get(0)[0], latest = rows.get(0)[1];
        double prev = rows.size() > 1 ? rows.get(1)[1] : Double.NaN, yoy = Double.NaN;
        for (double[] r : rows) {
            if (Math.abs(latestDay - r[0] - 365) <= 20 && r[1] != 0) { yoy = (latest - r[1]) / Math.abs(r[1]) * 100; break; }
        }
        return new double[]{latestDay, latest, prev, yoy};
    }

    private static String fmt(double v) { return Double.isFinite(v) ? String.format(Locale.ROOT, "%.2f", v) : ""; }

    private static JsonNode rows(JsonNode n) {
        if (n == null) return n;
        if (n.isArray()) return n;
        for (String k : List.of("data", "resCmpData", "rows")) if (n.path(k).isArray()) return n.path(k);
        return n.path("data");
    }

    /** First non-blank value among candidate field names (exact match, then case-insensitive). */
    private static String text(JsonNode r, String... keys) {
        for (String k : keys) {
            JsonNode v = r.get(k);
            if (v != null && !v.isNull() && !v.asText().isBlank()) return v.asText().trim();
        }
        for (var it = r.fieldNames(); it.hasNext(); ) {
            String f = it.next();
            for (String k : keys) if (f.equalsIgnoreCase(k)) {
                JsonNode v = r.get(f);
                if (v != null && !v.isNull() && !v.asText().isBlank()) return v.asText().trim();
            }
        }
        return "";
    }

    private static void write(Path file, String header, List<String> rows) throws Exception {
        var lines = new ArrayList<String>();
        lines.add("# GENERATED by NseReferenceFetcher " + Instant.now() + ". Do not edit: put corrections in ../" + file.getFileName());
        lines.add(header);
        lines.addAll(rows);
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.write(tmp, lines);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
