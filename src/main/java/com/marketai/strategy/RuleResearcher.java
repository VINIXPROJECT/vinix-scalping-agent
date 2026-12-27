package com.marketai.strategy;

import com.marketai.ai.AiTrader;
import com.marketai.audit.Candles;
import com.marketai.phase4.Journal;
import com.marketai.phase4.Telegram;
import com.marketai.audit.Ohlcv;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

/**
 * Rule researcher: the AI looks at why the rules on NIFTY, BANKNIFTY and SENSEX failed and proposes new CALLS-ONLY variants (only the numbers of two
 * existing rule types can change). The APP tests each proposal on history with the same split, charges and bar as the strategy finder; the AI never
 * grades its own idea. The bar rises a little as the total number of rules tried grows, because more tries means more luck.
 *
 * Life of a rule: REJECTED (failed the bar) | WATCH (passed: followed on paper only, labelled "Watch: AI rule ...") |
 * CONFIRMED (closed at least 20 paper trades, positive in R and rupees after charges: now counts as the index's approved calls rule and goes through
 * the same audit, AI judge and live gates as any approved rule) | RETIRED (20 paper trades and not positive).
 * It never touches limits, the audit or the live switches.
 */
@Service
public class RuleResearcher {
    public static final int MAX_PER_INDEX_PER_DAY = 6, MAX_WATCH_PER_INDEX = 5, CONFIRM_TRADES = 20;
    private static final String KEY = "rule-research-v1";

    public record Entry(String key, String symbol, String id, String label, String status, String day, String evidence,
                        double trainR, int trainTrades, double unseenR, int unseenTrades, double unseenPf, AiTrader.RuleProposal spec) {
        Entry with(String status, String evidence) { return new Entry(key, symbol, id, label, status, day, evidence, trainR, trainTrades, unseenR, unseenTrades, unseenPf, spec); }
    }

    public record Saved(List<Entry> entries, int totalTried, String lastRunDay, String lastNote) {}

    private final Journal journal;
    private final StrategyFinder finder;
    private final ShadowTracker shadow;
    private final AiTrader ai;
    private final Telegram telegram;
    private final List<Entry> entries = new ArrayList<>();
    private int totalTried;
    private String lastRunDay = "", lastNote = "No research run yet.";
    private volatile boolean running;

    public RuleResearcher(Journal journal, StrategyFinder finder, ShadowTracker shadow, AiTrader ai, Telegram telegram) {
        this.journal = journal; this.finder = finder; this.shadow = shadow; this.ai = ai; this.telegram = telegram;
        try {
            if (journal != null) journal.load(KEY, Saved.class).ifPresent(s -> {
                if (s.entries() != null) entries.addAll(s.entries());
                totalTried = s.totalTried(); lastRunDay = s.lastRunDay() == null ? "" : s.lastRunDay(); lastNote = s.lastNote() == null ? "" : s.lastNote();
            });
        } catch (RuntimeException ignored) { }
        for (var e : entries) if (live(e)) StrategyFinder.register(build(e.spec())); // rules still being followed or confirmed are known by id again after a restart
        if (finder != null) finder.setConfirmedLookup(this::confirmed);
    }

    private static boolean live(Entry e) { return "WATCH".equals(e.status()) || "CONFIRMED".equals(e.status()); }

    // ---------------------------------------------------------------- pure helpers (tested)

    /** More rules tried = more expected luck, so the unseen profit-factor bar goes up 0.02 per 50 tried, to at most 0.15. */
    static double pfExtra(int totalTried) { return Math.min(0.15, 0.02 * (totalTried / 50)); }

    /** CONFIRMED / RETIRED / null (keep watching) from the paper record of a watch rule. */
    static String verdictFor(int closedTrades, double totalR, double totalPnlInr) {
        if (closedTrades < CONFIRM_TRADES) return null;
        return totalR > 0 && totalPnlInr > 0 ? "CONFIRMED" : "RETIRED";
    }

    static String id(AiTrader.RuleProposal p) {
        return "bounce".equals(p.family())
                ? String.format(Locale.ROOT, "ai-bounce-d%d-t%.1f-s%d-e%d", p.drop(), p.target(), p.startMinute(), p.endMinute())
                : String.format(Locale.ROOT, "ai-range-l%d-k%d-t%.1f-s%d-e%d", p.lookback(), p.touches(), p.target(), p.startMinute(), p.endMinute());
    }

    private static String hm(int minute) { return String.format("%02d:%02d", minute / 60, minute % 60); }

    /** The runnable rule for a (clamped) proposal. Both types are calls-only. */
    static StrategyFinder.Variant build(AiTrader.RuleProposal p) {
        String window = hm(p.startMinute()) + "-" + hm(p.endMinute());
        if ("bounce".equals(p.family())) {
            var params = new MoreSetups.BounceParams(p.target(), p.startMinute(), p.endMinute(), p.drop(), 0.8, p.drop() + 4);
            return new StrategyFinder.Variant(id(p), "bounce",
                    String.format(Locale.ROOT, "AI rule: bounce after a %dx-range fall, target %.1fx, entries %s, out in 30 min", p.drop(), p.target(), window),
                    30, p.target(), (c, d, n) -> MoreSetups.bounce(c, n, params), 1, 2, false);
        }
        var params = new MoreSetups.RangeParams(p.target(), p.startMinute(), p.endMinute(), p.lookback(), p.touches(), 4, 15, 0.5);
        return new StrategyFinder.Variant(id(p), "range",
                String.format(Locale.ROOT, "AI rule: range scalp at support, %d-minute range, %d touches, target %.1fx, entries %s, out in 20 min", p.lookback(), p.touches(), p.target(), window),
                20, p.target(), (c, d, n) -> MoreSetups.rangeSupport(c, n, params), 1, 2, false);
    }

    // ---------------------------------------------------------------- state

    private synchronized void save() {
        try { if (journal != null) journal.save(KEY, new Saved(List.copyOf(entries), totalTried, lastRunDay, lastNote)); } catch (RuntimeException ignored) { }
    }

    /** Variants followed on paper for an index (WATCH entries). */
    public synchronized List<StrategyFinder.Variant> watchVariants(String key) {
        var out = new ArrayList<StrategyFinder.Variant>();
        for (var e : entries) if (e.key().equals(key) && "WATCH".equals(e.status())) { var v = StrategyFinder.variant(e.id()); if (v != null) out.add(v); }
        return out;
    }

    /** The confirmed rule for an index (the one with the best unseen result when several), or null. */
    public synchronized StrategyFinder.ConfirmedRule confirmed(String key) {
        Entry best = null;
        for (var e : entries) if (e.key().equals(key) && "CONFIRMED".equals(e.status()) && (best == null || e.unseenR() > best.unseenR())) best = e;
        return best == null ? null : new StrategyFinder.ConfirmedRule(best.id(), best.label(), best.evidence());
    }

    private synchronized boolean tried(String key, String id) {
        for (var e : entries) if (e.key().equals(key) && e.id().equals(id)) return true;
        return false;
    }

    public synchronized Map<String, Object> status() {
        var m = new LinkedHashMap<String, Object>();
        m.put("running", running);
        m.put("totalTried", totalTried);
        m.put("pfExtra", pfExtra(totalTried));
        m.put("lastRunDay", lastRunDay);
        m.put("lastNote", lastNote);
        m.put("confirmTrades", CONFIRM_TRADES);
        var rows = new ArrayList<Map<String, Object>>();
        for (var e : entries) {
            if ("REJECTED".equals(e.status())) continue; // rejected ones are only counted
            var r = new LinkedHashMap<String, Object>();
            r.put("symbol", e.symbol()); r.put("label", e.label()); r.put("status", e.status()); r.put("day", e.day());
            r.put("trainTrades", e.trainTrades()); r.put("trainR", e.trainR()); r.put("unseenTrades", e.unseenTrades()); r.put("unseenR", e.unseenR());
            r.put("unseenPf", e.unseenPf()); r.put("evidence", e.evidence());
            rows.add(r);
        }
        m.put("rules", rows);
        return m;
    }

    // ---------------------------------------------------------------- daily work

    @Scheduled(scheduler="agents",initialDelay = 300_000, fixedDelay = 600_000)
    public void tick() {
        try {
            Instant now = Instant.now();
            DayOfWeek d = LocalDate.ofInstant(now, Candles.IST).getDayOfWeek();
            if (d == DayOfWeek.SATURDAY || d == DayOfWeek.SUNDAY || Candles.minuteOfDay(now) < 15 * 60 + 40) return;
            String today = Candles.day(now).toString();
            confirmWatchers();
            synchronized (this) { if (today.equals(lastRunDay)) return; }
            if (ai.mode() == AiTrader.Mode.OFF || !ai.configured() || "RUNNING".equals(finder.progress().state())) return;
            run(today);
        } catch (RuntimeException ignored) { }
    }

    /** Runs the research now (button or schedule). Returns a one-line result. */
    public String run(String today) {
        if (running) return "A research run is already in progress.";
        if (ai.mode() == AiTrader.Mode.OFF || !ai.configured()) return "Turn the AI trader on first (Shadow is enough).";
        running = true;
        int triedNow = 0, passed = 0;
        var notes = new ArrayList<String>();
        try {
            for (String key : finder.indexKeys()) {
                var outcome = finder.outcome(key);
                if (outcome == null) { notes.add(key + ": the strategy finder has no result yet"); continue; }
                var data = new LinkedHashMap<String, Object>();
                data.put("index", outcome.symbol());
                data.put("finderVerdict", outcome.verdict());
                var top = new ArrayList<Map<String, Object>>();
                for (var s : outcome.top()) {
                    var t = new LinkedHashMap<String, Object>();
                    t.put("rule", s.label()); t.put("trainTrades", s.train().trades()); t.put("trainAvgR", round(s.train().avgR()));
                    t.put("unseenTrades", s.unseen().trades()); t.put("unseenAvgR", round(s.unseen().avgR())); t.put("unseenProfitFactor", round(s.unseen().profitFactor()));
                    top.add(t);
                }
                data.put("bestRules", top);
                var done = new ArrayList<String>();
                synchronized (this) { for (var e : entries) if (e.key().equals(key)) done.add(e.id()); }
                data.put("alreadyTried", done);
                var proposals = ai.proposeRules(data);
                if (proposals == null) { notes.add(outcome.symbol() + ": the AI gave no answer"); continue; }
                List<Ohlcv> bars;
                try { bars = finder.bars(key); } catch (Exception ex) { notes.add(outcome.symbol() + ": candles failed (" + ex.getMessage() + ")"); continue; }
                int n = 0;
                for (var p : proposals) {
                    if (n >= MAX_PER_INDEX_PER_DAY) break;
                    var v = build(p);
                    if (tried(key, v.id())) continue;
                    n++; triedNow++;
                    StrategyFinder.register(v);
                    var sc = finder.test(key, v, bars);
                    double extra; synchronized (this) { extra = pfExtra(totalTried); totalTried++; }
                    String why = StrategyFinder.rejection(sc, outcome.symbol(), extra);
                    String status = why == null ? "WATCH" : "REJECTED";
                    String ev = why == null ? String.format(Locale.ROOT, "Passed history tests (bar raised by %.2f for %d rules tried): training %.2fR x %d, unseen %.2fR x %d, profit factor %.2f. Now followed on paper.",
                            extra, totalTried, sc.train().avgR(), sc.train().trades(), sc.unseen().avgR(), sc.unseen().trades(), sc.unseen().profitFactor()) : why;
                    synchronized (this) {
                        entries.add(new Entry(key, outcome.symbol(), v.id(), v.label(), status, today, ev, sc.train().avgR(), sc.train().trades(),
                                sc.unseen().avgR(), sc.unseen().trades(), sc.unseen().profitFactor(), p));
                    }
                    if (why == null) { passed++; notes.add(outcome.symbol() + ": " + v.label()); } else StrategyFinder.unregister(v.id());
                }
                trimWatch(key);
            }
            String note = String.format(Locale.ROOT, "%s: tried %d new rules, %d passed to paper watch (%d tried in total).%s",
                    today, triedNow, passed, totalTried, notes.isEmpty() ? "" : " " + String.join("; ", notes) + ".");
            synchronized (this) { lastRunDay = today; lastNote = note; }
            save();
            try { if (journal != null) journal.event("AI_RESEARCH", Map.of("day", today, "tried", triedNow, "passed", passed)); } catch (RuntimeException ignored) { }
            try { telegram.send("AI RESEARCHER: " + note + " A passed rule is paper-only until it closes " + CONFIRM_TRADES + " positive paper trades."); } catch (RuntimeException ignored) { }
            return note;
        } finally { running = false; }
    }

    /** At most MAX_WATCH_PER_INDEX rules are followed per index: the weakest unseen results are retired. */
    private synchronized void trimWatch(String key) {
        var watching = new ArrayList<Entry>();
        for (var e : entries) if (e.key().equals(key) && "WATCH".equals(e.status())) watching.add(e);
        if (watching.size() <= MAX_WATCH_PER_INDEX) return;
        watching.sort(Comparator.comparingDouble(Entry::unseenR));
        for (int i = 0; i < watching.size() - MAX_WATCH_PER_INDEX; i++) replace(watching.get(i), watching.get(i).with("RETIRED", "Retired: more rules than the paper tracker follows; this had the weakest unseen result."));
    }

    private synchronized void replace(Entry old, Entry neu) {
        int i = entries.indexOf(old);
        if (i >= 0) entries.set(i, neu);
        if (!live(neu)) StrategyFinder.unregister(neu.id());
        save();
    }

    /** Looks at the paper record of each watched rule: 20 closed paper trades decide CONFIRMED or RETIRED. */
    @SuppressWarnings("unchecked")
    void confirmWatchers() {
        Map<String, Object> stats = shadow.stats();
        var by = (Map<String, Map<String, Object>>) stats.get("byStrategy");
        if (by == null) return;
        List<Entry> watching;
        synchronized (this) { watching = entries.stream().filter(e -> "WATCH".equals(e.status())).toList(); }
        for (var e : watching) {
            var g = by.get(AiTrader.WATCH_PREFIX + e.label());
            if (g == null) continue;
            int count = ((Number) g.get("count")).intValue();
            double r = ((Number) g.get("totalR")).doubleValue(), inr = ((Number) g.getOrDefault("netInr", g.get("totalPnlInr"))).doubleValue();
            String v = verdictFor(count, r, inr);
            if (v == null) continue;
            String ev = String.format(Locale.ROOT, "%s Paper record: %d closed trades, %.2fR in total, INR %.0f after charges.", e.evidence(), count, r, inr);
            replace(e, e.with(v, ev));
            try {
                telegram.send("AI RESEARCHER: " + e.symbol() + " rule " + (v.equals("CONFIRMED") ? "CONFIRMED on paper and now used as the approved calls rule" : "RETIRED (paper record not positive)")
                        + ": " + e.label() + ". " + count + " paper trades, " + String.format(Locale.ROOT, "%.2fR", r) + ", INR " + Math.round(inr) + ".");
            } catch (RuntimeException ignored) { }
        }
    }

    private static double round(double v) { return Math.round(v * 100) / 100.0; }
}
