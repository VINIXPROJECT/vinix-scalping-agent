package com.marketai.strategy;

import com.marketai.ai.AiTrader;
import com.marketai.audit.Candles;
import com.marketai.phase4.Journal;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Losing-streak pause. When the last N closed app trades (default 3) all lost money, new suggestions and orders stop for the
 * rest of that day and the next trading day, then resume at 09:15. While the app is off, an AI agent writes a post-mortem of
 * those trades (see LossStreakWatcher). Only trades that close after this feature first started, and after the previous
 * pause ended, count toward a streak. The state is kept in the journal, so a restart does not lift a pause.
 */
@Service
public class LossStreak {
    /** One closed trade, as the post-mortem and the dashboard see it. */
    public record Line(String id, String symbol, String underlying, String direction, String setup, double entry, double exit,
                       double stop, double target, int quantity, double pnl, Instant opened, Instant closed, String reason, String exitKind) {}

    public record Episode(Instant triggeredAt, Instant resumeAt, List<Line> trades, double totalPnl, List<String> facts,
                          AiTrader.Postmortem analysis, Instant analysedAt, String note, int attempts,
                          AiTrader.Study study, Instant studiedAt, int studyRuns, int studyTries, String studyNote) {
        Episode withAnalysis(AiTrader.Postmortem a, Instant at) { return new Episode(triggeredAt, resumeAt, trades, totalPnl, facts, a, at, "", attempts + 1, study, studiedAt, studyRuns, studyTries, studyNote); }

        Episode withFailure(String why) { return new Episode(triggeredAt, resumeAt, trades, totalPnl, facts, analysis, analysedAt, why, attempts + 1, study, studiedAt, studyRuns, studyTries, studyNote); }

        Episode withStudy(AiTrader.Study st, Instant at) { return new Episode(triggeredAt, resumeAt, trades, totalPnl, facts, analysis, analysedAt, note, attempts, st, at, studyRuns + 1, studyTries + 1, ""); }

        Episode withStudyFailure(String why) { return new Episode(triggeredAt, resumeAt, trades, totalPnl, facts, analysis, analysedAt, note, attempts, study, studiedAt, studyRuns, studyTries + 1, why); }
    }

    public record Saved(Instant since, List<Episode> episodes) {}

    static final int MAX_ATTEMPTS = 6, MAX_STUDY_TRIES = 6, KEEP = 10;
    /** The study is refreshed this long before trading resumes, so the plan reflects the latest candles. */
    static final Duration REFRESH_BEFORE = Duration.ofMinutes(45);
    /** A study is shown to the AI judge for this many days after trading resumes. */
    static final int JUDGE_DAYS = 5;
    static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("EEE d MMM 'at' HH:mm", Locale.ENGLISH).withZone(Candles.IST);

    private final java.util.function.Consumer<Saved> saver;
    private final int trades;
    private final int offDays;
    private Instant since;
    private final List<Episode> episodes = new ArrayList<>();

    @Autowired
    public LossStreak(Journal journal, @Value("${safety.loss-streak.trades:3}") int trades, @Value("${safety.loss-streak.off-days:1}") int offDays) {
        this(load(journal), v -> { try { journal.save("loss-streak-v1", v); } catch (RuntimeException ignored) { } }, trades, offDays);
    }

    private static Saved load(Journal journal) {
        try { return journal.load("loss-streak-v1", Saved.class).orElse(null); } catch (RuntimeException e) { return null; }
    }

    /** Also used by tests: a saved state (or null) and where to write changes. */
    LossStreak(Saved saved, java.util.function.Consumer<Saved> saver, int trades, int offDays) {
        this.saver = saver;
        this.trades = trades;
        this.offDays = Math.max(0, offDays);
        if (saved != null) {
            since = saved.since();
            if (saved.episodes() != null) episodes.addAll(saved.episodes());
        }
        if (since == null) {
            since = Instant.now();
            save();
        }
    }

    public boolean enabled() { return trades > 0; }

    public int trades() { return trades; }

    public int offDays() { return offDays; }

    private void save() {
        saver.accept(new Saved(since, List.copyOf(episodes)));
    }

    // ------------------------------------------------------------------ the rule (pure parts are static and tested)
    /** 09:15 IST on the day after the off days: the loss day, then offDays full trading days (weekdays), then back on. */
    public static Instant resumeAt(Instant lossAt, int offDays) {
        LocalDate d = Candles.day(lossAt);
        for (int i = 0; i <= offDays; i++) d = nextWeekday(d);
        return d.atTime(9, 15).atZone(Candles.IST).toInstant();
    }

    static LocalDate nextWeekday(LocalDate d) {
        LocalDate n = d.plusDays(1);
        while (n.getDayOfWeek() == DayOfWeek.SATURDAY || n.getDayOfWeek() == DayOfWeek.SUNDAY) n = n.plusDays(1);
        return n;
    }

    /** The last n trades when they all lost money, else an empty list. Trades are those closed after countFrom. */
    static List<Line> streak(List<Line> closed, Instant countFrom, int n) {
        if (n <= 0) return List.of();
        var after = new ArrayList<Line>();
        for (var l : closed) if (l.closed() != null && l.closed().isAfter(countFrom)) after.add(l);
        after.sort(Comparator.comparing(Line::closed));
        if (after.size() < n) return List.of();
        var tail = new ArrayList<>(after.subList(after.size() - n, after.size()));
        for (var l : tail) if (!(l.pnl() < 0)) return List.of();
        return tail;
    }

    /** How the exit price compares with the plan: the stop, the target, or neither (time exit or closed by hand). */
    static String exitKind(double entry, double exit, double stop, double target) {
        if (stop > 0 && exit <= stop * 1.02) return "stop";
        if (target > 0 && exit >= target * 0.98) return "target";
        return "time or manual exit";
    }

    /** Plain facts the dashboard shows even without the AI. */
    static List<String> facts(List<Line> t) {
        var out = new ArrayList<String>();
        if (t.isEmpty()) return out;
        var syms = new LinkedHashSet<String>();
        long up = 0;
        for (var l : t) { syms.add(l.underlying() == null || l.underlying().isEmpty() ? l.symbol() : l.underlying()); if ("CE".equals(l.direction())) up++; }
        out.add(syms.size() == 1 ? "All " + t.size() + " trades were on " + syms.iterator().next() : "Trades were on " + String.join(", ", syms));
        if (up == t.size()) out.add("All were bought on an up signal");
        else if (up == 0) out.add("All were bought on a down signal");
        else out.add(up + " up signals and " + (t.size() - up) + " down signals");
        long stops = t.stream().filter(l -> "stop".equals(l.exitKind())).count();
        long timed = t.stream().filter(l -> "time or manual exit".equals(l.exitKind())).count();
        out.add(stops + " closed at the stop, " + timed + " at the time exit or by hand");
        var mins = new ArrayList<String>();
        for (var l : t) if (l.opened() != null && l.closed() != null) mins.add(Math.max(0, Duration.between(l.opened(), l.closed()).toMinutes()) + " min");
        if (!mins.isEmpty()) out.add("Time from suggestion to close: " + String.join(", ", mins));
        return out;
    }

    // ------------------------------------------------------------------ state
    private Instant countFrom() {
        Instant from = since;
        for (var e : episodes) if (e.resumeAt().isAfter(from)) from = e.resumeAt();
        return from;
    }

    private Episode current(Instant now) {
        if (episodes.isEmpty()) return null;
        var e = episodes.get(episodes.size() - 1);
        return now.isBefore(e.resumeAt()) ? e : null;
    }

    /** Looks at the closed trades; when the last N all lost, starts a pause and returns it. */
    public synchronized Episode evaluate(List<Line> closed, Instant now) {
        if (!enabled() || current(now) != null) return null;
        var tail = streak(closed, countFrom(), trades);
        if (tail.isEmpty()) return null;
        double total = 0;
        for (var l : tail) total += l.pnl();
        var ep = new Episode(now, resumeAt(tail.get(tail.size() - 1).closed(), offDays), List.copyOf(tail), Math.round(total * 100) / 100.0, facts(tail), null, null, "", 0, null, null, 0, 0, "");
        episodes.add(ep);
        while (episodes.size() > KEEP) episodes.remove(0);
        save();
        return ep;
    }

    /** Why new trades are off right now, or null when they are on. */
    public synchronized String pauseReason(Instant now) {
        var e = current(now);
        if (e == null) return null;
        return trades + " losing trades in a row: trading is off until " + WHEN.format(e.resumeAt());
    }

    public String pauseReason() { return pauseReason(Instant.now()); }

    /** The newest pause that still has no analysis and has attempts left, else null. */
    public synchronized Episode needsAnalysis() {
        if (episodes.isEmpty()) return null;
        var e = episodes.get(episodes.size() - 1);
        return e.analysis() == null && e.attempts() < MAX_ATTEMPTS ? e : null;
    }


    // ------------------------------------------------------------------ pause-day study
    /**
     * The newest pause that needs a study written now: none yet (once the post-mortem is written or has run out of tries), or one
     * written earlier that is due a refresh in the last 45 minutes before trading resumes. Null when nothing is due.
     */
    public synchronized Episode studyDue(Instant now) {
        var e = current(now);
        if (e == null || e.studyTries() >= MAX_STUDY_TRIES) return null;
        if (e.study() == null) return e.analysis() != null || e.attempts() >= MAX_ATTEMPTS ? e : null;
        boolean window = !now.isBefore(e.resumeAt().minus(REFRESH_BEFORE));
        return window && e.studiedAt() != null && e.studiedAt().isBefore(e.resumeAt().minus(REFRESH_BEFORE)) && e.studyRuns() < 2 ? e : null;
    }

    public synchronized void recordStudy(Instant triggeredAt, AiTrader.Study st, Instant now) { replace(triggeredAt, e -> e.withStudy(st, now)); }

    public synchronized void recordStudyFailure(Instant triggeredAt, String why) { replace(triggeredAt, e -> e.withStudyFailure(why)); }

    /** The study to show the AI judge: from the pause it was written in, until 5 days after trading resumed. Null otherwise. */
    public synchronized AiTrader.Study activeStudy(Instant now) {
        if (episodes.isEmpty()) return null;
        var e = episodes.get(episodes.size() - 1);
        if (e.study() == null || now.isAfter(e.resumeAt().plus(Duration.ofDays(JUDGE_DAYS)))) return null;
        return e.study();
    }

    public synchronized void recordAnalysis(Instant triggeredAt, AiTrader.Postmortem a, Instant now) { replace(triggeredAt, e -> e.withAnalysis(a, now)); }

    public synchronized void recordFailure(Instant triggeredAt, String why) { replace(triggeredAt, e -> e.withFailure(why)); }

    private void replace(Instant triggeredAt, java.util.function.UnaryOperator<Episode> f) {
        for (int i = 0; i < episodes.size(); i++) {
            if (episodes.get(i).triggeredAt().equals(triggeredAt)) {
                episodes.set(i, f.apply(episodes.get(i)));
                save();
                return;
            }
        }
    }

    public synchronized Map<String, Object> status(List<Line> closed, Instant now) {
        var m = new LinkedHashMap<String, Object>();
        m.put("enabled", enabled());
        m.put("trades", trades);
        m.put("offDays", offDays);
        var cur = current(now);
        m.put("paused", cur != null);
        m.put("reason", cur == null ? "" : pauseReason(now));
        m.put("resumeAt", cur == null ? null : cur.resumeAt().toString());
        int run = 0;
        if (enabled()) {
            var after = new ArrayList<Line>();
            Instant from = countFrom();
            for (var l : closed) if (l.closed() != null && l.closed().isAfter(from)) after.add(l);
            after.sort(Comparator.comparing(Line::closed).reversed());
            for (var l : after) { if (l.pnl() < 0) run++; else break; }
        }
        m.put("run", Math.min(run, trades));
        m.put("episode", episodes.isEmpty() ? null : episodes.get(episodes.size() - 1));
        m.put("pauses", episodes.size());
        return m;
    }
}
