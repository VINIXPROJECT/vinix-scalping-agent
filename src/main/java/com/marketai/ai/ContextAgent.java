package com.marketai.ai;

import com.marketai.audit.AuditReference;
import com.marketai.audit.Candles;
import com.marketai.audit.EventCalendar;
import com.marketai.phase4.Journal;
import com.marketai.strategy.ShadowTracker;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

/**
 * Context agent: a second AI that runs BEFORE the rules and labels every watched underlying GO, CAUTION or SKIP, with a
 * direction lean (UP, DOWN, NEUTRAL) and a short reason. It is SHADOW ONLY: nothing is blocked or changed by a label.
 * Each rule signal that the forward test closes is matched to the label that was current when the signal appeared, so the
 * dashboard can show whether signals on GO days really did better than signals on SKIP days. Only that evidence can
 * justify using the labels as a filter later. It sees candles, the F&amp;O ban list and your event file, not news.
 */
@Service
public class ContextAgent {
    public record Label(Instant at, String key, String symbol, String verdict, String lean, String reason) {}

    public record Saved(boolean on, List<Label> labels) {}

    public record Group(String name, int count, int wins, double winRatePct, double avgR, double totalR) {}

    public record Outcomes(List<Group> byVerdict, List<Group> byLean, int matched, int unmatched, String reading) {}

    public static final String GO = "GO", CAUTION = "CAUTION", SKIP = "SKIP";
    public static final int MIN_EACH = 10, MIN_MATCHED = 30;
    static final int KEEP = 600;
    static final long FRESH_SECONDS = 3 * 3600;

    private final AiTrader ai;
    private final Journal journal;
    private final AuditReference reference;
    private final int minutes;
    private final List<Label> labels = new ArrayList<>();
    private volatile boolean on = true;
    private volatile Instant lastRun;
    private volatile String lastError = "";

    @Autowired
    public ContextAgent(AiTrader ai, Journal journal, AuditReference reference, @Value("${ai.context.minutes:30}") int minutes) {
        this.ai = ai;
        this.journal = journal;
        this.reference = reference;
        this.minutes = Math.max(10, minutes);
        try {
            journal.load("context-agent-v1", Saved.class).ifPresent(s -> {
                on = s.on();
                if (s.labels() != null) labels.addAll(s.labels());
            });
        } catch (RuntimeException ignored) { }
    }

    public int minutes() { return minutes; }

    public boolean isOn() { return on; }

    /** Needs its own switch on, an AI key, and the AI trader not Off. */
    public boolean active() { return on && ai.configured() && ai.mode() != AiTrader.Mode.OFF; }

    public synchronized void setOn(boolean v) {
        on = v;
        save();
    }

    private void save() {
        try { journal.save("context-agent-v1", new Saved(on, List.copyOf(labels))); } catch (RuntimeException ignored) { }
    }

    // ------------------------------------------------------------------ running it
    /**
     * Label the snapshot. keyBySymbol maps the upper-case symbol used in the snapshot to its instrument key.
     * Returns the number of labels stored, 0 when nothing ran, -1 when the AI gave no usable answer.
     */
    public int refresh(List<Map<String, Object>> snapshot, Map<String, String> keyBySymbol, Instant now) {
        if (!active() || snapshot.isEmpty()) return 0;
        List<AiTrader.Context> raw = ai.context(snapshot, extras(snapshot, keyBySymbol, now));
        if (raw == null) {
            lastError = ai.lastError();
            return -1;
        }
        int stored = 0;
        var go = 0;
        var caution = 0;
        var skip = 0;
        synchronized (this) {
            for (var c : raw) {
                String sym = c.underlying() == null ? "" : c.underlying().toUpperCase(Locale.ROOT);
                String key = keyBySymbol.get(sym);
                if (key == null || !valid(c.verdict())) continue;
                String lean = c.lean().equals("UP") || c.lean().equals("DOWN") ? c.lean() : "NEUTRAL";
                labels.add(new Label(now, key, sym, c.verdict(), lean, c.reason() == null ? "" : c.reason()));
                stored++;
                if (GO.equals(c.verdict())) go++; else if (CAUTION.equals(c.verdict())) caution++; else skip++;
            }
            while (labels.size() > KEEP) labels.remove(0);
            lastRun = now;
            lastError = "";
            save();
        }
        ai.log("CONTEXT", "-", stored + " labels", "GO " + go + ", CAUTION " + caution + ", SKIP " + skip + " (shadow only)");
        return stored;
    }

    static boolean valid(String v) { return GO.equals(v) || CAUTION.equals(v) || SKIP.equals(v); }

    Map<String, Object> extras(List<Map<String, Object>> snapshot, Map<String, String> keyBySymbol, Instant now) {
        var m = new LinkedHashMap<String, Object>();
        LocalDate today = Candles.day(now);
        m.put("time", now.atZone(Candles.IST).toLocalTime().withNano(0).toString());
        m.put("weekday", today.getDayOfWeek().toString());
        var symbols = new ArrayList<String>();
        for (var s : snapshot) symbols.add(String.valueOf(s.get("symbol")));
        if (reference == null) return m;
        Set<String> banned = null;
        try { banned = reference.banned(); } catch (RuntimeException ignored) { }
        if (banned == null) m.put("banList", "not available");
        else {
            var hit = new ArrayList<String>();
            for (String s : symbols) if (banned.contains(s.toUpperCase(Locale.ROOT))) hit.add(s);
            m.put("inBanList", hit);
        }
        var ev = new ArrayList<Map<String, Object>>();
        try {
            var all = reference.events();
            for (String s : symbols) {
                String key = keyBySymbol.get(s.toUpperCase(Locale.ROOT));
                boolean index = key != null && key.contains("_INDEX|");
                for (var e : EventCalendar.applicable(all, s, index, today, 1)) {
                    var row = new LinkedHashMap<String, Object>();
                    row.put("symbol", s); row.put("date", e.date().toString()); row.put("type", e.type()); row.put("severity", e.severity().name());
                    ev.add(row);
                }
            }
        } catch (RuntimeException ignored) { }
        m.put("events", ev);
        return m;
    }

    // ------------------------------------------------------------------ reading the labels
    /** The label that was current at time t for this instrument (the latest one up to 3 hours old), or null. */
    public synchronized Label labelAt(String key, Instant t) { return pick(labels, key, t); }

    static Label pick(List<Label> all, String key, Instant t) {
        Label best = null;
        for (var l : all) {
            if (!l.key().equals(key) || l.at().isAfter(t) || t.getEpochSecond() - l.at().getEpochSecond() > FRESH_SECONDS) continue;
            if (best == null || !l.at().isBefore(best.at())) best = l; // on a tie the later entry wins
        }
        return best;
    }

    /** The newest label of each underlying, by symbol. */
    public synchronized List<Label> latest() {
        var by = new LinkedHashMap<String, Label>();
        for (var l : labels) {
            var old = by.get(l.key());
            if (old == null || !l.at().isBefore(old.at())) by.put(l.key(), l);
        }
        var out = new ArrayList<>(by.values());
        out.sort(Comparator.comparing(Label::symbol));
        return out;
    }

    // ------------------------------------------------------------------ does it help? (pure, tested)
    public static Outcomes outcomes(List<Label> labels, List<ShadowTracker.Shadow> trades) {
        var names = List.of(GO, CAUTION, SKIP, "No label");
        var lean = List.of("With the lean", "Against the lean", "Neutral", "No label");
        var v = new LinkedHashMap<String, double[]>();
        var l = new LinkedHashMap<String, double[]>();
        for (String n : names) v.put(n, new double[3]);
        for (String n : lean) l.put(n, new double[3]);
        int matched = 0, unmatched = 0;
        for (var t : trades) {
            Label lab = t.created == null ? null : pick(labels, t.underlyingKey, t.created);
            String vn = lab == null ? "No label" : lab.verdict();
            String ln;
            if (lab == null) ln = "No label";
            else if (lab.lean().equals("NEUTRAL")) ln = "Neutral";
            else if (("CE".equals(t.direction) && lab.lean().equals("UP")) || ("PE".equals(t.direction) && lab.lean().equals("DOWN"))) ln = "With the lean";
            else ln = "Against the lean";
            if (lab == null) unmatched++; else matched++;
            add(v.get(vn), t.r);
            add(l.get(ln), t.r);
        }
        var byVerdict = groups(v);
        return new Outcomes(byVerdict, groups(l), matched, unmatched, reading(byVerdict, matched));
    }

    private static void add(double[] g, double r) {
        g[0]++;
        if (r > 0) g[1]++;
        g[2] += r;
    }

    private static List<Group> groups(Map<String, double[]> m) {
        var out = new ArrayList<Group>();
        m.forEach((n, g) -> out.add(new Group(n, (int) g[0], (int) g[1], g[0] == 0 ? 0 : 100.0 * g[1] / g[0], g[0] == 0 ? 0 : g[2] / g[0], g[2])));
        return out;
    }

    static String reading(List<Group> byVerdict, int matched) {
        if (matched < MIN_MATCHED) return "Collecting data: " + matched + " of " + MIN_MATCHED + " rule signals have a label so far.";
        Group go = byVerdict.get(0), skip = byVerdict.get(2);
        if (go.count() < MIN_EACH || skip.count() < MIN_EACH)
            return "Not enough yet: it needs at least " + MIN_EACH + " signals on both GO and SKIP days (now " + go.count() + " and " + skip.count() + ").";
        if (skip.avgR() < go.avgR())
            return String.format(Locale.ROOT, "SKIP days did worse (%.2fR per signal) than GO days (%.2fR). The filter may help; keep watching before using it.", skip.avgR(), go.avgR());
        return String.format(Locale.ROOT, "SKIP days did not do worse (%.2fR per signal) than GO days (%.2fR). Using the labels as a filter would not have helped.", skip.avgR(), go.avgR());
    }

    public Map<String, Object> status(List<ShadowTracker.Shadow> ruleTrades) {
        var m = new LinkedHashMap<String, Object>();
        m.put("on", on); m.put("active", active()); m.put("configured", ai.configured()); m.put("aiMode", ai.mode());
        m.put("minutes", minutes); m.put("lastRun", lastRun == null ? "Never" : lastRun.toString()); m.put("lastError", lastError);
        m.put("labels", latest());
        List<Label> snap;
        synchronized (this) { snap = List.copyOf(labels); }
        m.put("outcomes", outcomes(snap, ruleTrades));
        m.put("minMatched", MIN_MATCHED); m.put("minEach", MIN_EACH);
        return m;
    }
}
