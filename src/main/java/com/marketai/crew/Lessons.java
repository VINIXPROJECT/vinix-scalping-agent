package com.marketai.crew;

import com.marketai.ai.AiTrader;
import com.marketai.audit.Candles;
import com.marketai.phase4.Journal;
import com.marketai.strategy.ShadowTracker;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.*;

/**
 * The Chronicler's notebook. After every closed trade (paper or live, any rule) the AI writes one short lesson. Separately, and without the AI,
 * the app counts closed trades by underlying, direction and time window: when a group has at least MIN_TRADES trades and a clearly negative
 * average (at most MAX_AVG_R), that group becomes a skip filter. The average is option money after charges in units of the option risk (see
 * ShadowTracker.guardR), not the index move. The AI scalper has its own filters: they never mix with the fixed rules.
 * Filters only ever make the agent skip more; they drop out by themselves when the
 * recent results stop supporting them. The AI never creates, loosens or removes a filter.
 */
@Service
public class Lessons {
    public static final int MIN_TRADES = 8, LOOKBACK_DAYS = 60, MAX_LESSONS = 200, BATCH = 6;
    public static final double MAX_AVG_R = -0.3;
    private static final String KEY = "lessons-v1";

    public record Lesson(String id, Instant closedAt, String underlying, String direction, String kind, String window, double r, String outcome, String text) {}
    public record Filter(String underlying, String direction, String window, int trades, double avgR, String reason) {}
    record Saved(List<Lesson> lessons, List<String> reviewed) {}

    private final Journal journal;
    private final ShadowTracker shadow;
    private final AiTrader ai;
    private final CrewBoard board;
    private final List<Lesson> lessons = new ArrayList<>();
    private final LinkedHashSet<String> reviewed = new LinkedHashSet<>();
    private volatile List<Filter> filters = List.of(), scalperFilters = List.of();

    @Autowired
    public Lessons(Journal journal, ShadowTracker shadow, AiTrader ai, CrewBoard board) {
        this.journal = journal; this.shadow = shadow; this.ai = ai; this.board = board;
        try {
            if (journal != null) journal.load(KEY, Saved.class).ifPresent(s -> {
                if (s.lessons() != null) lessons.addAll(s.lessons());
                if (s.reviewed() != null) reviewed.addAll(s.reviewed());
            });
        } catch (RuntimeException ignored) { }
    }

    // ------------------------------------------------------------------ pure parts
    /** Two-hour windows of the Indian session. */
    public static String window(Instant t) {
        int h = ZonedDateTime.ofInstant(t, Candles.IST).getHour();
        return h < 11 ? "09-11" : h < 13 ? "11-13" : "13-15";
    }

    /** Skip filters from closed trades: groups with enough trades and a clearly negative average R. Pure. */
    public static List<Filter> computeFilters(List<ShadowTracker.Shadow> closed, Instant now) {
        var groups = new TreeMap<String, List<ShadowTracker.Shadow>>();
        Instant since = now.minus(Duration.ofDays(LOOKBACK_DAYS));
        for (var s : closed) {
            if (s.created == null || s.closed == null || s.closed.isBefore(since) || s.underlyingSymbol == null || s.direction == null || ShadowTracker.guardR(s) == null) continue;
            groups.computeIfAbsent(s.underlyingSymbol + "|" + s.direction + "|" + window(s.created), k -> new ArrayList<>()).add(s);
        }
        var out = new ArrayList<Filter>();
        for (var e : groups.entrySet()) {
            var list = e.getValue();
            if (list.size() < MIN_TRADES) continue;
            double avg = list.stream().mapToDouble(ShadowTracker::guardR).average().orElse(0);
            if (avg > MAX_AVG_R) continue;
            String[] k = e.getKey().split("\\|");
            out.add(new Filter(k[0], k[1], k[2], list.size(), avg,
                    String.format(Locale.ROOT, "%s %s between %s IST: %d closed trades averaged %.2fR after charges", k[0], k[1], k[2].replace("-", " and "), list.size(), avg)));
        }
        return out;
    }

    public static Map<String, Object> describe(ShadowTracker.Shadow s) {
        var m = new LinkedHashMap<String, Object>();
        m.put("id", s.id.toString());
        m.put("underlying", s.underlyingSymbol);
        m.put("direction", s.direction);
        m.put("kind", s.strategy == null ? "Breakout option" : s.strategy);
        m.put("openedAtIST", ZonedDateTime.ofInstant(s.created, Candles.IST).toLocalTime().withSecond(0).withNano(0).toString());
        m.put("minutesHeld", s.closed == null ? 0 : Duration.between(s.created, s.closed).toMinutes());
        m.put("result", s.outcome);
        m.put("r", Math.round(s.r * 100) / 100.0);
        Double net = ShadowTracker.netInr(s);
        if (net != null) m.put("rupeesAfterCharges", Math.round(net));
        if (s.triggers != null) m.put("startedBy", s.triggers);
        if (s.worstUnderlying != 0) m.put("wentAgainstItInR", Math.round(Math.abs(s.worstUnderlying - s.underlyingEntry) / Math.max(1e-9, Math.abs(s.underlyingEntry - s.underlyingStop)) * 100) / 100.0);
        if (s.rightAfterStop) m.put("reachedTargetAfterTheStop", true);
        return m;
    }

    // ------------------------------------------------------------------ use
    /** Why this setup should be skipped now, or null. */
    public String avoid(String underlyingSymbol, String direction, Instant now) {
        return find(filters, underlyingSymbol, direction, now);
    }

    /** The same for the AI scalper, from its own trades only. */
    public String avoidScalper(String underlyingSymbol, String direction, Instant now) { return find(scalperFilters, underlyingSymbol, direction, now); }

    private static String find(List<Filter> from, String underlyingSymbol, String direction, Instant now) {
        String w = window(now);
        for (var f : from)
            if (f.underlying().equals(underlyingSymbol) && f.direction().equalsIgnoreCase(direction) && f.window().equals(w)) return f.reason();
        return null;
    }

    public List<Filter> filters() { return filters; }

    /** The rules' and the scalper's filters together, for the Crew page. */
    public List<Filter> allFilters() { var out = new ArrayList<>(filters); out.addAll(scalperFilters); return out; }

    static boolean scalp(String strategy) { return strategy != null && strategy.startsWith(AiTrader.SCALP); }

    /** The latest lessons from the AI scalper's own trades, and its active filters. */
    public synchronized List<String> scalperLines(int n) {
        var out = new ArrayList<String>();
        for (var f : scalperFilters) out.add("LOSING GROUP: " + f.reason());
        for (int i = lessons.size() - 1; i >= 0 && n > 0; i--) if (scalp(lessons.get(i).kind())) { out.add(line(lessons.get(i))); n--; }
        return out;
    }

    private static String line(Lesson l) { return l.underlying() + " " + l.direction() + " " + l.window() + " (" + l.outcome() + ", " + String.format(Locale.ROOT, "%.1fR", l.r()) + "): " + l.text(); }

    public synchronized List<Lesson> recent(int n) {
        int from = Math.max(0, lessons.size() - n);
        var out = new ArrayList<>(lessons.subList(from, lessons.size()));
        Collections.reverse(out);
        return out;
    }

    /** The latest lessons as plain lines for the AI prompts. */
    public synchronized List<String> promptLines(int n) {
        var out = new ArrayList<String>();
        for (int i = lessons.size() - 1; i >= 0 && n > 0; i--) if (!scalp(lessons.get(i).kind())) { out.add(line(lessons.get(i))); n--; }
        for (var f : filters) out.add("FILTER ACTIVE: " + f.reason());
        return out;
    }

    public synchronized int count() { return lessons.size(); }

    // ------------------------------------------------------------------ the job
    @Scheduled(scheduler="agents",initialDelay = 120_000, fixedDelay = 300_000)
    public void tick() {
        try {
            var closed = shadow.closedAll().stream().filter(s -> !ShadowTracker.isCrewCopy(s.strategy)).toList(); // the copies that score the crew would count a setup twice
            filters = computeFilters(closed.stream().filter(s -> !scalp(s.strategy)).toList(), Instant.now());
            scalperFilters = computeFilters(closed.stream().filter(s -> scalp(s.strategy)).toList(), Instant.now());
            board.beat("Chronicler", count() + " lessons written, " + allFilters().size() + " skip filter(s) active, " + closed.size() + " closed trades studied.");
            if (ai.mode() == AiTrader.Mode.OFF || !ai.configured()) return;
            var todo = new ArrayList<ShadowTracker.Shadow>();
            synchronized (this) {
                for (var s : closed) { if (!reviewed.contains(s.id.toString()) && todo.size() < BATCH) todo.add(s); }
            }
            if (todo.isEmpty()) return;
            var rows = new ArrayList<Map<String, Object>>();
            for (var s : todo) rows.add(describe(s));
            var notes = ai.reviewTrades(rows); // AI call outside any lock
            synchronized (this) {
                var byId = new HashMap<String, ShadowTracker.Shadow>();
                for (var s : todo) byId.put(s.id.toString(), s);
                for (var n : notes) {
                    var s = byId.get(n.id());
                    if (s == null) continue;
                    lessons.add(new Lesson(n.id(), s.closed, s.underlyingSymbol, s.direction, s.strategy == null ? "Breakout option" : s.strategy, window(s.created), s.r, s.outcome, n.lesson()));
                    reviewed.add(n.id());
                }
                while (lessons.size() > MAX_LESSONS) lessons.remove(0);
                while (reviewed.size() > 3000) { var it = reviewed.iterator(); it.next(); it.remove(); }
            }
            save();
        } catch (RuntimeException ignored) { }
    }

    private synchronized void save() {
        try { if (journal != null) journal.save(KEY, new Saved(List.copyOf(lessons), List.copyOf(reviewed))); } catch (RuntimeException ignored) { }
    }
}
