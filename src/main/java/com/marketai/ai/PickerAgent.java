package com.marketai.ai;

import com.marketai.audit.AuditReference;
import com.marketai.audit.Candles;
import com.marketai.phase4.Journal;
import com.marketai.strategy.ShadowTracker;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;

/**
 * Stock picker agent: an AI that ranks the few underlyings (indices and F&amp;O stocks) that look best to focus on in the
 * next hour. It is SHADOW ONLY: the scanner still looks at everything and no suggestion is blocked or changed. Each rule
 * signal that the forward test closes is matched to the list that was current when it appeared, so the dashboard can show
 * whether signals on picked underlyings really did better than the others. Only that evidence can justify letting the
 * picks steer the scanner later.
 */
@Service
public class PickerAgent {
    public record Chosen(String key, String symbol, int rank, String lean, String reason) {}

    public record Run(Instant at, List<Chosen> picks, int universe) {}

    public record Saved(boolean on, List<Run> runs) {}

    public record Group(String name, int count, int wins, double winRatePct, double avgR, double totalR) {}

    public record Outcomes(List<Group> groups, int matched, int unmatched, String reading) {}

    public static final int MIN_EACH = 15, MIN_MATCHED = 40, TOP = 5;
    static final int KEEP = 60;
    static final long FRESH_SECONDS = 2 * 3600;

    private final AiTrader ai;
    private final Journal journal;
    private final AuditReference reference;
    private final int minutes;
    private final List<Run> runs = new ArrayList<>();
    private volatile boolean on = true;
    private volatile String lastError = "";

    @Autowired
    public PickerAgent(AiTrader ai, Journal journal, AuditReference reference, @Value("${ai.picker.minutes:60}") int minutes) {
        this.ai = ai;
        this.journal = journal;
        this.reference = reference;
        this.minutes = Math.max(15, minutes);
        try {
            journal.load("picker-agent-v1", Saved.class).ifPresent(s -> {
                on = s.on();
                if (s.runs() != null) runs.addAll(s.runs());
            });
        } catch (RuntimeException ignored) { }
    }

    public int minutes() { return minutes; }

    public boolean isOn() { return on; }

    public boolean active() { return on && ai.configured() && ai.mode() != AiTrader.Mode.OFF; }

    public synchronized void setOn(boolean v) {
        on = v;
        save();
    }

    private void save() {
        try { journal.save("picker-agent-v1", new Saved(on, List.copyOf(runs))); } catch (RuntimeException ignored) { }
    }

    /** Ask the AI for the best underlyings. Returns the number picked, 0 when nothing ran, -1 when the AI gave no usable answer. */
    public int refresh(List<Map<String, Object>> snapshot, Map<String, String> keyBySymbol, Instant now) {
        if (!active() || snapshot.isEmpty()) return 0;
        var extras = new LinkedHashMap<String, Object>();
        extras.put("time", now.atZone(Candles.IST).toLocalTime().withNano(0).toString());
        extras.put("weekday", Candles.day(now).getDayOfWeek().toString());
        Set<String> banned = Set.of();
        try {
            if (reference != null) {
                var b = reference.banned();
                if (b != null) banned = b;
                var inBan = new ArrayList<String>();
                for (var s : snapshot) if (banned.contains(String.valueOf(s.get("symbol")).toUpperCase(Locale.ROOT))) inBan.add(String.valueOf(s.get("symbol")));
                extras.put("inBanList", inBan);
            }
        } catch (RuntimeException ignored) { }
        List<AiTrader.Pick> raw = ai.pick(snapshot, extras, TOP);
        if (raw == null) {
            lastError = ai.lastError();
            return -1;
        }
        var picks = clean(raw, keyBySymbol, banned);
        synchronized (this) {
            runs.add(new Run(now, picks, snapshot.size()));
            while (runs.size() > KEEP) runs.remove(0);
            lastError = "";
            save();
        }
        var names = new ArrayList<String>();
        for (var c : picks) names.add(c.symbol() + " " + c.lean());
        ai.log("PICKER", "-", picks.size() + " picks", (names.isEmpty() ? "none looked clean" : String.join(", ", names)) + " (shadow only)");
        return picks.size();
    }

    /** Keeps only known, not banned, non-repeated underlyings with a usable direction; ranks 1..n in the order given. */
    static List<Chosen> clean(List<AiTrader.Pick> raw, Map<String, String> keyBySymbol, Set<String> banned) {
        var sorted = new ArrayList<>(raw);
        sorted.sort(Comparator.comparingInt(AiTrader.Pick::rank));
        var out = new ArrayList<Chosen>();
        var seen = new HashSet<String>();
        for (var p : sorted) {
            String sym = p.underlying() == null ? "" : p.underlying().toUpperCase(Locale.ROOT);
            String key = keyBySymbol.get(sym);
            if (key == null || banned.contains(sym) || !seen.add(sym)) continue;
            if (!"UP".equals(p.lean()) && !"DOWN".equals(p.lean())) continue;
            out.add(new Chosen(key, sym, out.size() + 1, p.lean(), p.reason() == null ? "" : p.reason()));
            if (out.size() >= TOP) break;
        }
        return out;
    }

    // ------------------------------------------------------------------ reading the picks
    /** The newest list up to 2 hours old at time t, or null when there was none. */
    public synchronized Run runAt(Instant t) { return runAt(runs, t); }

    static Run runAt(List<Run> all, Instant t) {
        Run best = null;
        for (var r : all) {
            if (r.at().isAfter(t) || t.getEpochSecond() - r.at().getEpochSecond() > FRESH_SECONDS) continue;
            if (best == null || !r.at().isBefore(best.at())) best = r;
        }
        return best;
    }

    /** The pick for this instrument on the list that was current at time t, or null (not picked, or no list). */
    public synchronized Chosen pickFor(String key, Instant t) { return find(runAt(runs, t), key); }

    static Chosen find(Run r, String key) {
        if (r == null) return null;
        for (var c : r.picks()) if (c.key().equals(key)) return c;
        return null;
    }

    public synchronized Run latest() { return runs.isEmpty() ? null : runs.get(runs.size() - 1); }

    // ------------------------------------------------------------------ does it help? (pure, tested)
    public static Outcomes outcomes(List<Run> runs, List<ShadowTracker.Shadow> trades) {
        var names = List.of("Picked, in the picked direction", "Picked, against the pick", "Not picked", "No list yet");
        var g = new LinkedHashMap<String, double[]>();
        for (String n : names) g.put(n, new double[3]);
        int matched = 0, unmatched = 0;
        for (var t : trades) {
            Run r = t.created == null ? null : runAt(runs, t.created);
            String n;
            if (r == null) n = names.get(3);
            else {
                var c = find(r, t.underlyingKey);
                if (c == null) n = names.get(2);
                else if (("CE".equals(t.direction) && c.lean().equals("UP")) || ("PE".equals(t.direction) && c.lean().equals("DOWN"))) n = names.get(0);
                else n = names.get(1);
            }
            if (r == null) unmatched++; else matched++;
            var a = g.get(n);
            a[0]++;
            if (t.r > 0) a[1]++;
            a[2] += t.r;
        }
        var out = new ArrayList<Group>();
        g.forEach((n, a) -> out.add(new Group(n, (int) a[0], (int) a[1], a[0] == 0 ? 0 : 100.0 * a[1] / a[0], a[0] == 0 ? 0 : a[2] / a[0], a[2])));
        return new Outcomes(out, matched, unmatched, reading(out, matched));
    }

    static String reading(List<Group> g, int matched) {
        if (matched < MIN_MATCHED) return "Collecting data: " + matched + " of " + MIN_MATCHED + " rule signals fall inside a picker list so far.";
        Group picked = g.get(0), other = g.get(2);
        if (picked.count() < MIN_EACH || other.count() < MIN_EACH)
            return "Not enough yet: it needs at least " + MIN_EACH + " signals both on picked underlyings in the picked direction and on the others (now " + picked.count() + " and " + other.count() + ").";
        if (picked.avgR() > other.avgR())
            return String.format(Locale.ROOT, "Picked underlyings did better (%.2fR per signal) than the others (%.2fR). The picks may help; keep watching before letting them steer the scanner.", picked.avgR(), other.avgR());
        return String.format(Locale.ROOT, "Picked underlyings did not do better (%.2fR per signal) than the others (%.2fR). Letting the picks steer the scanner would not have helped.", picked.avgR(), other.avgR());
    }

    public Map<String, Object> status(List<ShadowTracker.Shadow> ruleTrades) {
        var m = new LinkedHashMap<String, Object>();
        m.put("on", on); m.put("active", active()); m.put("configured", ai.configured()); m.put("aiMode", ai.mode());
        m.put("minutes", minutes); m.put("lastError", lastError);
        var l = latest();
        m.put("lastRun", l == null ? "Never" : l.at().toString());
        m.put("picks", l == null ? List.of() : l.picks());
        m.put("universe", l == null ? 0 : l.universe());
        List<Run> snap;
        synchronized (this) { snap = List.copyOf(runs); }
        m.put("outcomes", outcomes(snap, ruleTrades));
        m.put("minMatched", MIN_MATCHED); m.put("minEach", MIN_EACH);
        return m;
    }
}
