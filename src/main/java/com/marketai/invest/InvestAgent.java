package com.marketai.invest;

import com.marketai.ai.InvestAi;
import com.marketai.audit.AuditData;
import com.marketai.audit.Ohlcv;
import com.marketai.phase4.Journal;
import com.marketai.phase4.Telegram;
import com.marketai.upstox.UpstoxTokenService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The stock ideas agent. After the market closes it reads every NSE stock's daily history, shortlists quality uptrends and penny stocks
 * whose trend has just turned up, asks the AI analyst (fundamentals and news from the web) about the shortlist, and sends only the
 * stocks the AI rates BUY with enough confidence to Telegram, with a stop and nearby targets from the chart.
 * It never places an order: these are ideas for you to act on yourself. Nothing is sent on a day with no good idea.
 */
@Service
public class InvestAgent {
    public record Idea(String date, String symbol, String name, String kind, double price, double stop, double target1, double target2,
                       double rewardRisk, double score, String verdict, int confidence, String thesis, List<String> risks,
                       String fundamentals, double longTarget, String horizon, boolean webChecked) {}

    public record Saved(Map<String, String> sent, List<Idea> ideas, String lastScanDay) {}

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    static final String SAVE_ID = "invest-v1";

    private final InvestUniverse universe;
    private final WebClient client;
    private final UpstoxTokenService tokens;
    private final InvestAi ai;
    private final Telegram telegram;
    private final Journal journal;
    private final boolean enabled;
    private final double pennyMax;
    private final int minConfidence, maxIdeasPerDay, qualityCandidates, pennyCandidates, repeatDays;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> { var t = new Thread(r, "invest-agent"); t.setDaemon(true); return t; });

    private volatile boolean running, stop;
    private volatile String phase = "Idle", error = "";
    private volatile Instant startedAt, finishedAt;
    private volatile int total, done, withData, qualityShortlist, pennyShortlist, assessed, sentNow;
    private final Map<String, String> sent = new LinkedHashMap<>();
    private final Deque<Idea> ideas = new ArrayDeque<>();
    private final List<String> shortlistNames = new ArrayList<>();

    public InvestAgent(InvestUniverse universe, WebClient upstoxWebClient, UpstoxTokenService tokens, InvestAi ai, Telegram telegram, Journal journal,
                       @Value("${invest.enabled:true}") boolean enabled, @Value("${invest.penny-max-price:50}") double pennyMax,
                       @Value("${invest.min-confidence:70}") int minConfidence, @Value("${invest.max-ideas-per-day:6}") int maxIdeasPerDay,
                       @Value("${invest.quality-candidates:12}") int qualityCandidates, @Value("${invest.penny-candidates:10}") int pennyCandidates,
                       @Value("${invest.repeat-days:14}") int repeatDays) {
        this.universe = universe; this.client = upstoxWebClient; this.tokens = tokens; this.ai = ai; this.telegram = telegram; this.journal = journal;
        this.enabled = enabled; this.pennyMax = pennyMax; this.minConfidence = minConfidence; this.maxIdeasPerDay = maxIdeasPerDay;
        this.qualityCandidates = qualityCandidates; this.pennyCandidates = pennyCandidates; this.repeatDays = repeatDays;
        try {
            journal.load(SAVE_ID, Saved.class).ifPresent(s -> {
                if (s.sent() != null) sent.putAll(s.sent());
                if (s.lastScanDay() != null) lastScanDay = s.lastScanDay();
                if (s.ideas() != null) s.ideas().forEach(ideas::addLast);
            });
        } catch (RuntimeException ignored) { }
    }

    static final java.time.LocalTime SCAN_FROM = java.time.LocalTime.of(16, 30), SCAN_UNTIL = java.time.LocalTime.of(23, 0);
    static final int MAX_ATTEMPTS_PER_DAY = 3;
    private volatile String lastScanDay = "";
    private volatile String attemptDay = "";
    private volatile int attempts;

    /** Pure: is today's scan due? Weekdays from 16:30 to 23:00, once a day, a failed run is tried again up to 3 times. */
    static boolean due(java.time.LocalDateTime now, String lastScanDay, int attemptsToday) {
        var dow = now.getDayOfWeek();
        if (dow == java.time.DayOfWeek.SATURDAY || dow == java.time.DayOfWeek.SUNDAY) return false;
        var t = now.toLocalTime();
        if (t.isBefore(SCAN_FROM) || t.isAfter(SCAN_UNTIL)) return false;
        return !now.toLocalDate().toString().equals(lastScanDay) && attemptsToday < MAX_ATTEMPTS_PER_DAY;
    }

    /**
     * Fully automatic: checks every 10 minutes and starts the scan once a weekday after 16:30. If the app was started after 16:30 (or the Upstox
     * login only came later) the scan still runs the same evening, so nothing needs to be clicked. Skipped when switched off.
     */
    @Scheduled(scheduler="agents",initialDelay = 60_000, fixedDelay = 600_000)
    public void scheduled() {
        if (!enabled || running) return;
        var now = java.time.LocalDateTime.now(IST);
        String today = now.toLocalDate().toString();
        if (!today.equals(attemptDay)) { attemptDay = today; attempts = 0; }
        if (!due(now, lastScanDay, attempts)) return;
        if (!ai.configured() || !tokens.hasToken()) return; // waits quietly until the login and key exist; no attempt is used up
        attempts++;
        start();
    }

    public synchronized boolean start() {
        if (running) return false;
        running = true; stop = false; error = ""; done = 0; total = 0; withData = 0; qualityShortlist = 0; pennyShortlist = 0; assessed = 0; sentNow = 0;
        startedAt = Instant.now(); finishedAt = null; phase = "Starting";
        worker.execute(() -> { try { run(); } catch (Throwable e) { error = String.valueOf(e.getMessage()); phase = "Failed"; } finally {
            running = false; finishedAt = Instant.now();
            // a scan that could not finish says so on Telegram, instead of silence
            if (!stop && (phase.startsWith("Stopped") || phase.startsWith("Failed")) && !error.isBlank()) {
                try { telegram.send("VINIX: STOCK IDEAS SCAN could not finish: " + (error.length() > 300 ? error.substring(0, 300) : error)); } catch (RuntimeException ignored) { }
            }
        } });
        return true;
    }

    public void stop() { stop = true; }

    void run() throws Exception {
        if (!ai.configured()) { error = "No AI key set (ANTHROPIC_API_KEY or OPENAI_API_KEY): nothing to judge the shortlist with."; phase = "Stopped"; return; }
        if (!tokens.hasToken()) { error = "Log in to Upstox first: the scan needs daily price history."; phase = "Stopped"; return; }
        phase = "Loading the NSE stock list";
        var list = universe.load();
        total = list.size();
        var quality = new ArrayList<StockScreen.Pick>();
        var penny = new ArrayList<StockScreen.Pick>();
        var names = new HashMap<String, String>();
        phase = "Reading daily prices";
        LocalDate to = LocalDate.now(IST), from = to.minusDays(420);
        int failures = 0;
        for (var s : list) {
            if (stop) { phase = "Stopped"; return; }
            done++;
            names.put(s.symbol(), s.name());
            try {
                var node = client.get().uri(u -> u.pathSegment("v3", "historical-candle", s.key(), "days", "1", to.toString(), from.toString()).build())
                        .headers(h -> h.setBearerAuth(tokens.requireToken())).retrieve().bodyToMono(com.fasterxml.jackson.databind.JsonNode.class).block(Duration.ofSeconds(20));
                var bars = new ArrayList<>(AuditData.parse(node));
                bars.sort(Comparator.comparing(Ohlcv::time));
                var m = StockScreen.metrics(s.symbol(), bars);
                if (m.isPresent()) {
                    withData++;
                    StockScreen.quality(m.get()).ifPresent(quality::add);
                    StockScreen.penny(m.get(), pennyMax).ifPresent(penny::add);
                }
                failures = 0;
            } catch (WebClientResponseException e) {
                if (e.getStatusCode().value() == 429) { sleep(5000); } else if (e.getStatusCode().value() == 401) { error = "Upstox login expired during the scan."; phase = "Stopped"; return; }
                if (++failures >= 40) { error = "Too many price requests failed (last: " + e.getStatusCode() + ")."; phase = "Stopped"; return; }
            } catch (RuntimeException e) {
                if (++failures >= 40) { error = "Too many price requests failed (last: " + e.getMessage() + ")."; phase = "Stopped"; return; }
            }
            sleep(200);
        }
        quality.sort(Comparator.comparingDouble(StockScreen.Pick::score).reversed());
        penny.sort(Comparator.comparingDouble(StockScreen.Pick::score).reversed());
        qualityShortlist = quality.size(); pennyShortlist = penny.size();
        var todo = new ArrayList<StockScreen.Pick>();
        pick(quality, qualityCandidates, todo);
        pick(penny, pennyCandidates, todo);
        phase = "Checking " + todo.size() + " stocks with the AI analyst";
        var found = new ArrayList<Idea>();
        var checked = new ArrayList<String[]>(); // symbol, kind, verdict, confidence, one-line reason
        int failedChecks = 0;
        for (var p : todo) {
            if (stop) { phase = "Stopped"; return; }
            var m = p.metrics();
            var v = ai.assess(facts(p, names.getOrDefault(m.symbol(), m.symbol())), "PENNY".equals(p.kind()));
            if (v == null) { error = ai.lastError(); failedChecks++; if (error.contains("limit")) break; continue; }
            assessed++;
            checked.add(new String[]{m.symbol(), p.kind(), v.verdict(), String.valueOf(v.confidence()), v.thesis() == null ? "" : v.thesis()});
            if (v.buy(minConfidence)) found.add(idea(p, names.getOrDefault(m.symbol(), m.symbol()), v));
        }
        found.sort(Comparator.comparingInt(Idea::confidence).reversed());
        phase = "Sending to Telegram";
        for (var i : found) {
            if (sentNow >= maxIdeasPerDay) break;
            if (telegram.send(format(i))) {
                sentNow++;
                synchronized (this) { sent.put(i.symbol(), i.date()); ideas.addFirst(i); while (ideas.size() > 30) ideas.removeLast(); }
            }
        }
        lastScanDay = LocalDate.now(IST).toString();
        synchronized (this) { journal.save(SAVE_ID, new Saved(new LinkedHashMap<>(sent), new ArrayList<>(ideas), lastScanDay)); }
        phase = "Done: " + found.size() + " good idea(s), " + sentNow + " sent";
        try { telegram.send(scanSummary(lastScanDay, total, withData, qualityShortlist, pennyShortlist, todo.size(), checked, failedChecks, sentNow, minConfidence, error)); } catch (RuntimeException ignored) { }
    }

    /**
     * The evening scan report, sent every time the scan finishes, even when no stock qualified: how many stocks were screened, how many the AI checked,
     * how many ideas were sent, and what the AI said about each stock it checked and did not send (rating, confidence, one-line reason).
     */
    static String scanSummary(String date, int total, int withData, int qualityShort, int pennyShort, int toCheck, List<String[]> checked, int failedChecks, int sent, int minConfidence, String error) {
        var sb = new StringBuilder("VINIX: STOCK IDEAS SCAN " + date + ": screened " + withData + " of " + total + " stocks; shortlist " + qualityShort + " quality and " + pennyShort
                + " penny; the AI checked " + checked.size() + " of " + toCheck + (failedChecks > 0 ? " (" + failedChecks + " had no usable answer)" : "") + "; ideas sent: " + sent + " (need BUY with " + minConfidence + "%+ confidence).");
        if (!error.isBlank() && failedChecks > 0) sb.append(" Last problem: ").append(error.length() > 160 ? error.substring(0, 160) : error).append('.');
        var rest = new ArrayList<String[]>();
        for (var c : checked) if (!("BUY".equals(c[2]) && Integer.parseInt(c[3]) >= minConfidence)) rest.add(c);
        if (!rest.isEmpty()) {
            sb.append("\n\nChecked but not sent:");
            int n = 0;
            for (var c : rest) {
                if (n++ >= 20) { sb.append("\n... and ").append(rest.size() - 20).append(" more"); break; }
                String why = c[4].replace('\n', ' ');
                if (why.length() > 110) why = why.substring(0, 110) + "...";
                sb.append("\n").append(c[0]).append(" (").append("PENNY".equals(c[1]) ? "penny" : "quality").append(") ").append(c[2]).append(' ').append(c[3]).append("%: ").append(why);
            }
        }
        String out = sb.toString();
        return out.length() > 3800 ? out.substring(0, 3800) : out;
    }

    /** Skips stocks sent in the last repeat-days and takes the best remaining. */
    void pick(List<StockScreen.Pick> sorted, int limit, List<StockScreen.Pick> out) {
        int n = 0;
        for (var p : sorted) {
            if (n >= limit) break;
            if (recentlySent(p.metrics().symbol(), LocalDate.now(IST))) continue;
            out.add(p); n++;
        }
    }

    synchronized boolean recentlySent(String symbol, LocalDate today) {
        String d = sent.get(symbol);
        if (d == null) return false;
        try { return LocalDate.parse(d).plusDays(repeatDays).isAfter(today); } catch (RuntimeException e) { return false; }
    }

    static Map<String, Object> facts(StockScreen.Pick p, String name) {
        var m = p.metrics();
        var f = new LinkedHashMap<String, Object>();
        f.put("symbol", m.symbol()); f.put("company", name); f.put("kind", p.kind());
        f.put("price", StockScreen.round(m.close()));
        f.put("sma50", StockScreen.round(m.sma50())); f.put("sma200", StockScreen.round(m.sma200()));
        f.put("high52w", StockScreen.round(m.high52())); f.put("low52w", StockScreen.round(m.low52()));
        f.put("return1m_pct", Math.round(m.ret1m() * 1000) / 10.0); f.put("return3m_pct", Math.round(m.ret3m() * 1000) / 10.0);
        f.put("return6m_pct", Math.round(m.ret6m() * 1000) / 10.0); f.put("return12m_pct", Math.round(m.ret12m() * 1000) / 10.0);
        f.put("avgTradedValue20d_crore", Math.round(m.avgValue20() / 1e5) / 100.0);
        f.put("volumeRatio5vs50", Math.round(m.volRatio() * 100) / 100.0);
        f.put("screenScore", Math.round(p.score()));
        f.put("stop", p.levels().stop()); f.put("target1", p.levels().target1()); f.put("target2", p.levels().target2());
        return f;
    }

    static Idea idea(StockScreen.Pick p, String name, InvestAi.Verdict v) {
        var m = p.metrics();
        double lt = v.longTarget() > m.close() ? v.longTarget() : 0;
        return new Idea(LocalDate.now(IST).toString(), m.symbol(), name, p.kind(), StockScreen.round(m.close()), p.levels().stop(), p.levels().target1(),
                p.levels().target2(), p.levels().rewardRisk(), Math.round(p.score()), v.verdict(), v.confidence(), v.thesis(), v.risks(), v.fundamentals(), lt, v.horizon(), v.webChecked());
    }

    /** The Telegram text for one idea. Plain text, short, with the levels first. */
    public static String format(Idea i) {
        var sb = new StringBuilder();
        sb.append("VINIX stock idea: ").append(i.symbol()).append(" (").append(i.name()).append(")\n");
        sb.append("PENNY".equals(i.kind()) ? "Penny stock, high risk, possible multi-bagger over 1 to 2 years\n" : "Uptrend, hold for weeks to months\n");
        sb.append("Price ").append(rs(i.price())).append("  |  AI confidence ").append(i.confidence()).append("%\n");
        sb.append("Nearby target ").append(rs(i.target1())).append(" (").append(pct(i.target1(), i.price())).append(")\n");
        sb.append("Next target ").append(rs(i.target2())).append(" (").append(pct(i.target2(), i.price())).append(")\n");
        sb.append("Stop ").append(rs(i.stop())).append(" (").append(pct(i.stop(), i.price())).append(")");
        sb.append("  |  reward to risk ").append(i.rewardRisk()).append("\n");
        if (i.longTarget() > 0) sb.append("AI estimate over ").append(i.horizon().isEmpty() ? "1 to 2 years" : i.horizon()).append(": ").append(rs(i.longTarget())).append(" (a guess, not a forecast)\n");
        if (!i.thesis().isEmpty()) sb.append("Why: ").append(i.thesis()).append("\n");
        if (!i.fundamentals().isEmpty()) sb.append("Business: ").append(i.fundamentals()).append("\n");
        if (!i.risks().isEmpty()) sb.append("Risks: ").append(String.join("; ", i.risks())).append("\n");
        if (!i.webChecked()) sb.append("Note: checked from the numbers only, no web search.\n");
        sb.append("An idea to research, not advice. You place the order yourself. Use the stop.");
        return sb.toString();
    }

    private static String rs(double v) { return "Rs " + (v >= 1000 ? String.format(Locale.ROOT, "%.0f", v) : String.format(Locale.ROOT, "%.2f", v)); }
    private static String pct(double to, double from) { double p = (to / from - 1) * 100; return (p >= 0 ? "+" : "") + String.format(Locale.ROOT, "%.1f", p) + "%"; }

    private static void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }

    public synchronized Map<String, Object> status() {
        var m = new LinkedHashMap<String, Object>();
        m.put("enabled", enabled); m.put("lastScanDay", lastScanDay); m.put("running", running); m.put("phase", phase); m.put("error", error);
        m.put("aiReady", ai.configured()); m.put("webSearch", ai.webSearch()); m.put("telegramReady", telegram.configured());
        m.put("pennyMaxPrice", pennyMax); m.put("minConfidence", minConfidence);
        m.put("startedAt", startedAt == null ? null : startedAt.toString()); m.put("finishedAt", finishedAt == null ? null : finishedAt.toString());
        m.put("stocksTotal", total); m.put("stocksRead", done); m.put("stocksWithHistory", withData);
        m.put("qualityShortlist", qualityShortlist); m.put("pennyShortlist", pennyShortlist); m.put("aiChecked", assessed); m.put("sentThisScan", sentNow);
        m.put("aiCallsToday", ai.callsToday()); m.put("aiCallsMax", ai.maxCallsPerDay());
        m.put("ideas", new ArrayList<>(ideas));
        return m;
    }
}
