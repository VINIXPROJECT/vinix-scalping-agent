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
 * the app counts verified closed trades by index, direction and time of day, and for the scalper also by kind of trade, market and version (see LessonRules). A losing group first gives a
 * warning, then a lower rank, and only with a long enough record a block, which ends by itself and is checked again. The AI scalper has its own groups: they never mix with the fixed rules.
 * Filters only ever make the agent skip more; they drop out by themselves when the
 * recent results stop supporting them. The AI never creates, loosens or removes a filter.
 */
@Service
public class Lessons {
    public static final int MAX_LESSONS = 200, BATCH = 6;
    private static final String KEY = "lessons-v1";

    public record Lesson(String id, Instant closedAt, String underlying, String direction, String kind, String window, double r, String outcome, String text) {}
    /** One line for the screen. level: WARN, PENALTY or BLOCK. until: the end of a block or of the trial after it, else null. seen: trades of this group since the block began, followed on paper. */
    public record Filter(String underlying, String direction, String window, int trades, double avgR, String reason, String level, String kind, String family, String regime, int days, double recentR, String until, int seen, Double seenR, boolean recovering, int times) {}
    record Blocks(List<LessonRules.Block> blocks) {}
    private static final String BLOCKS = "lesson-blocks-v1";
    record Saved(List<Lesson> lessons, List<String> reviewed) {}

    private final Journal journal;
    private final ShadowTracker shadow;
    private final AiTrader ai;
    private final CrewBoard board;
    private final List<Lesson> lessons = new ArrayList<>();
    private final LinkedHashSet<String> reviewed = new LinkedHashSet<>();
    private final Map<String, LessonRules.Block> blocks = new HashMap<>();
    private volatile Map<String, LessonRules.Stat> stats = Map.of(); private volatile List<Filter> all = List.of(); private volatile List<Map<String, Object>> compared = List.of();
    LessonRules.Limits limits = LessonRules.Limits.DEFAULT;
    @Autowired(required = false) com.marketai.phase4.RunHealth health = new com.marketai.phase4.RunHealth();
    @Autowired(required = false) void limits(@org.springframework.beans.factory.annotation.Value("${lessons.min-trades:30}") int trades, @org.springframework.beans.factory.annotation.Value("${lessons.min-days:10}") int days, @org.springframework.beans.factory.annotation.Value("${lessons.recent-trades:10}") int recent,
            @org.springframework.beans.factory.annotation.Value("${lessons.max-avg-r:-0.3}") double avg, @org.springframework.beans.factory.annotation.Value("${lessons.lookback-days:60}") int lookback, @org.springframework.beans.factory.annotation.Value("${lessons.block-days:5}") int block,
            @org.springframework.beans.factory.annotation.Value("${lessons.warn-trades:8}") int warn, @org.springframework.beans.factory.annotation.Value("${lessons.penalty-trades:15}") int penalty, @org.springframework.beans.factory.annotation.Value("${lessons.recovery-trades:5}") int recovery) {
        limits = new LessonRules.Limits(trades, days, recent, avg, lookback, block, warn, penalty, recovery);
    }

    @Autowired
    public Lessons(Journal journal, ShadowTracker shadow, AiTrader ai, CrewBoard board) {
        this.journal = journal; this.shadow = shadow; this.ai = ai; this.board = board;
        try {
            if (journal != null) journal.load(KEY, Saved.class).ifPresent(s -> {
                if (s.lessons() != null) lessons.addAll(s.lessons());
                if (s.reviewed() != null) reviewed.addAll(s.reviewed());
            });
            if (journal != null) journal.load(BLOCKS, Blocks.class).ifPresent(b -> { if (b.blocks() != null) for (var x : b.blocks()) if (x.key != null && x.until != null && x.from != null) blocks.put(x.key, x); });
        } catch (RuntimeException e) { health.fail("Lessons", "-", "reading the saved lessons", e); }
    }

    // ------------------------------------------------------------------ pure parts
    /** The part of the session, see LessonRules. */
    public static String window(Instant t) { return LessonRules.window(t); }

    private static String kind(ShadowTracker.Shadow s) { return scalp(s.strategy) ? "scalper" : "rules"; }
    /** Everything the finished trades say now. Called every few minutes, and by the tests. */
    synchronized void study(List<ShadowTracker.Shadow> closed, Instant now) {
        var groups = LessonRules.groups(closed, Lessons::kind, now, limits); boolean changed = LessonRules.step(blocks, groups, limits, now); var st = LessonRules.stats(groups, limits); var out = new ArrayList<Filter>();
        for (var e : st.entrySet()) {
            var b = blocks.get(e.getKey()); var w = LessonRules.wanted(e.getValue(), limits); if (b == null && w == LessonRules.Level.NONE) continue; var p = e.getKey().split("\\|"); if (b == null && p.length > 5 && e.getValue().trades() < limits.minTrades()) continue; // a small part of a wider group says nothing by itself
            var level = b == null ? w : b.recovering ? LessonRules.Level.PENALTY : LessonRules.Level.BLOCK; var since = b == null ? List.<Double>of() : groups.get(e.getKey()).stream().filter(s -> s.created.isAfter(b.from)).map(ShadowTracker::netR).toList(); var s = e.getValue();
            out.add(new Filter(p[2], p[3], p[4], s.trades(), s.avgR(), LessonRules.text(e.getKey(), s, b, limits), level.name(), p[0], p.length > 5 ? p[5] : null, p.length > 6 ? p[6] : null, s.days(), s.recentR(), b == null ? null : b.until.toString(), since.size(), since.isEmpty() ? null : since.stream().mapToDouble(x -> x).average().orElse(0), b != null && b.recovering, b == null ? 0 : b.times));
        }
        stats = st; all = List.copyOf(out); compared = LessonRules.compare(closed); if (changed) try { if (journal != null) journal.save(BLOCKS, new Blocks(List.copyOf(blocks.values()))); } catch (RuntimeException e) { health.fail("Lessons", "-", "saving the blocks", e); }
    }
    /** What the lessons say about this trade now. It never loosens anything: the least it can say is nothing. */
    public synchronized LessonRules.Verdict judge(LessonRules.Context c, Instant now) { return LessonRules.judge(c, stats, blocks, limits, now); }
    /** Results with and without the lessons, on the same trades. */
    public List<Map<String, Object>> compared() { return compared; }
    public LessonRules.Limits limits() { return limits; }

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
    /** The fixed rules: index, direction and time of day. */
    public LessonRules.Verdict rule(String underlyingSymbol, String direction, Instant now) { return judge(new LessonRules.Context("rules", null, underlyingSymbol, direction, now, null, null), now); }
    /** Why this setup should be skipped now, or null: only a block skips. */
    public String avoid(String underlyingSymbol, String direction, Instant now) { var v = rule(underlyingSymbol, direction, now); return v.level() == LessonRules.Level.BLOCK ? v.reason() : null; }

    /** The scalper, from its own trades of the same version only. */
    public LessonRules.Verdict scalper(String version, String underlyingSymbol, String direction, String family, String regime, Instant now) { return judge(new LessonRules.Context("scalper", version, underlyingSymbol, direction, now, family, regime), now); }

    public List<Filter> filters() { return all.stream().filter(f -> "rules".equals(f.kind())).toList(); }

    /** Everything that is active, for the screen. */
    public List<Filter> allFilters() { return all; }

    static boolean scalp(String strategy) { return strategy != null && strategy.startsWith(AiTrader.SCALP); }

    /** The latest lessons from the AI scalper's own trades, and its active filters. */
    public synchronized List<String> scalperLines(int n) {
        var out = new ArrayList<String>();
        for (var f : all) if ("scalper".equals(f.kind())) out.add("LOSING GROUP: " + f.reason());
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
        for (var f : filters()) if ("BLOCK".equals(f.level())) out.add("FILTER ACTIVE: " + f.reason());
        return out;
    }

    public synchronized int count() { return lessons.size(); }

    // ------------------------------------------------------------------ the job
    @Scheduled(scheduler="agents",initialDelay = 120_000, fixedDelay = 300_000)
    public void tick() {
        try {
            var closed = shadow.closedAll().stream().filter(s -> !ShadowTracker.isCrewCopy(s.strategy)).toList(); // the copies that score the crew would count a setup twice
            study(closed, Instant.now()); health.ok("Lessons", 300);
            board.beat("Chronicler", count() + " lessons written, " + all.stream().filter(f -> "BLOCK".equals(f.level())).count() + " block(s) and " + all.stream().filter(f -> !"BLOCK".equals(f.level())).count() + " warning(s) active, " + closed.size() + " closed trades studied.");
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
        } catch (RuntimeException e) { health.fail("Lessons", "-", "studying the finished trades", e); }
    }

    private synchronized void save() {
        try { if (journal != null) journal.save(KEY, new Saved(List.copyOf(lessons), List.copyOf(reviewed))); } catch (RuntimeException e) { health.fail("Lessons", "-", "saving", e); }
    }
}
