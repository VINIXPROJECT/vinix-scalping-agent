package com.marketai.flow;

import com.marketai.audit.Candles;
import com.marketai.phase4.Journal;

import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

/**
 * Why the order-flow rules did or did not trade, counted per day, stage, rule and index, and kept in the database: a restart in the middle of the day loses nothing. One record per day, so
 * a long history costs nothing while the app runs. Counting never decides anything, and a database problem never stops a look.
 */
public final class FlowStats {
    static final String OLD = "flow-stats", ID = "flow-stats:", INDEX = "flow-stats-days"; public static final int KEEP = 90; static final int LAST = 40, KINDS = 600;
    /** Where a look ended: the data was not good enough, the rules' own entry checks, the signs, a kept signal, the safety checks, or the last look at price and depth. */
    public enum Stage { DATA, SETUP, SIGNS, RETRY, ENTRY, FINAL, ERROR }
    /** How one look of one rule ended. NO_DATA and NO_SIGNS are never mixed: the first says nothing about the market. */
    public enum End { TAKEN, NO_DATA, NO_SIGNS, OTHER }
    public enum Retry { KEPT, ASKED_AGAIN, RECOVERED, EXPIRED, INVALID }
    private final Journal journal; private final int keep; private String day; private Map<String, Object> now; private boolean dirty;
    public FlowStats(Journal journal) { this(journal, KEEP); }
    public FlowStats(Journal journal, int keepDays) { this.journal = journal; this.keep = Math.max(1, Math.min(3650, keepDays)); }

    @SuppressWarnings("unchecked") private Map<String, Object> read(String id) {
        try { return journal == null ? null : (Map<String, Object>) journal.load(id, Map.class).map(m -> new LinkedHashMap<>((Map<String, Object>) m)).orElse(null); } catch (RuntimeException e) { warn("read", e); return null; }
    }
    private List<String> days() { var m = read(INDEX); var l = new TreeSet<String>(); if (m != null && m.get("days") instanceof List<?> x) x.forEach(d -> l.add(String.valueOf(d))); return new ArrayList<>(l); }
    private Map<String, Object> day(Instant at) {
        String d = Candles.day(at).toString(); if (d.equals(day)) return now; if (day != null) save();
        now = read(ID + d); day = d; dirty = false; if (now == null) now = new LinkedHashMap<>(); open(d); return now;
    }
    /** A new day: remember it, take over what the first version kept in one record, and let go of days beyond the limit. */
    @SuppressWarnings("unchecked") private void open(String today) {
        if (journal == null) return;
        try {
            var list = new TreeSet<>(days()); var old = read(OLD);
            if (old != null) { for (var e : old.entrySet()) if (e.getValue() instanceof Map<?, ?> m && list.add(e.getKey())) { if (e.getKey().equals(today) && now.isEmpty()) now = new LinkedHashMap<>((Map<String, Object>) m); journal.save(ID + e.getKey(), m); } journal.delete(OLD); }
            boolean changed = list.add(today) || old != null; String first = LocalDate.parse(today).minusDays(keep - 1L).toString();
            for (var it = list.iterator(); it.hasNext(); ) { String d = it.next(); if (d.compareTo(first) >= 0) break; it.remove(); journal.delete(ID + d); changed = true; }
            if (changed) journal.save(INDEX, Map.of("days", new ArrayList<>(list)));
        } catch (RuntimeException e) { warn("prepared", e); }
    }
    @SuppressWarnings("unchecked") private static Map<String, Object> part(Map<String, Object> m, String name) {
        var v = m.get(name); if (v instanceof LinkedHashMap<?, ?> x) return (Map<String, Object>) x; var n = v instanceof Map<?, ?> x ? new LinkedHashMap<>((Map<String, Object>) x) : new LinkedHashMap<String, Object>(); m.put(name, n); return n;
    }
    private static String add(Map<String, Object> m, String key) { if (m.size() >= KINDS && !m.containsKey(key)) key = "OTHER|other|other|too many kinds"; m.merge(key, 1, (a, b) -> ((Number) a).intValue() + 1); return key; }

    public synchronized void total(String what, Instant at) { add(part(day(at), "totals"), what); dirty = true; }
    public synchronized void said(String what, Instant at) { var d = day(at); d.put("last", what); d.put("lastAt", at.toString()); dirty = true; }
    public synchronized void end(End end, String rule, String index, Instant at) { add(part(day(at), "ends"), end + "|" + rule + "|" + index); dirty = true; }
    public synchronized void retry(Retry what, String rule, String index, Instant at) { add(part(day(at), "retries"), what + "|" + rule + "|" + index); dirty = true; }
    public void refused(Stage stage, String rule, String index, String text, Instant at) { refused(stage, rule, index, text, null, null, at); }
    /** seen = what was measured, need = what the rule asks for; the newest pair is kept with every count. Prices are taken out of the counted reason, or every refusal would be one of its own; the full text stays in the list of the latest. */
    public synchronized void refused(Stage stage, String rule, String index, String text, String seen, String need, Instant at) {
        if (seen == null && text != null && !code(text).equals(text)) seen = (text.length() > 200 ? text.substring(0, 200) : text).replace('|', '/'); // the numbers that were taken out of the counted reason
        var d = day(at); String key = add(part(d, "stages"), stage + "|" + rule + "|" + index + "|" + code(text)); if (seen != null) part(d, "seen").put(key, seen + (need == null ? "" : "|" + need)); dirty = true;
        if (stage == Stage.DATA || stage == Stage.SETUP && !(text != null && text.startsWith("Entry check"))) return; // counted every minute: not a list to read
        var l = new ArrayList<Object>(d.get("latest") instanceof List<?> x ? x : List.of()); var m = new LinkedHashMap<String, Object>(); m.put("at", at.toString()); m.put("stage", stage.name()); m.put("rule", rule); m.put("index", index); m.put("why", text == null ? "unknown" : text); m.put("seen", seen); m.put("need", need);
        l.add(m); while (l.size() > LAST) l.remove(0); d.put("latest", l);
    }
    static String code(String text) {
        if (text == null || text.isBlank()) return "unknown"; String t = text.replace('|', '/'); if (!t.matches("[A-Z0-9_]+") && !t.matches("only \\d of \\d signs agree") && !t.matches("\\d signs disagree")) t = t.replaceAll("[-+₹]?\\d[\\d,]*(\\.\\d+)?", "#");
        return t.length() > 90 ? t.substring(0, 90) : t;
    }
    public synchronized void save() {
        if (!dirty || day == null || journal == null) return; try { journal.save(ID + day, now); dirty = false; } catch (RuntimeException e) { warn("saved", e); }
    }
    private static void warn(String what, RuntimeException e) { org.slf4j.LoggerFactory.getLogger(FlowStats.class).warn("Order-flow counts could not be {}: {}", what, e.getMessage()); }

    private static List<Map<String, Object>> stages(Map<String, Object> d) {
        var rows = new ArrayList<Map<String, Object>>(); var seen = part(d, "seen");
        part(d, "stages").forEach((k, v) -> { var p = k.split("\\|", 4); if (p.length < 4) return; var m = new LinkedHashMap<String, Object>(); m.put("stage", p[0]); m.put("rule", p[1]); m.put("index", p[2]); m.put("why", p[3]); m.put("count", v); var s = seen.get(k) == null ? null : String.valueOf(seen.get(k)).split("\\|", 2); m.put("seen", s == null ? null : s[0]); m.put("need", s == null || s.length < 2 ? null : s[1]); rows.add(m); });
        rows.sort(Comparator.comparingInt((Map<String, Object> r) -> ((Number) r.get("count")).intValue()).reversed()); return rows;
    }
    private static List<Map<String, Object>> counts(Map<String, Object> d, String name) {
        var rows = new ArrayList<Map<String, Object>>(); part(d, name).forEach((k, v) -> { var p = k.split("\\|", 3); if (p.length == 3) rows.add(new LinkedHashMap<>(Map.of("what", p[0], "rule", p[1], "index", p[2], "count", v))); }); return rows;
    }
    /** Totals by name, the last thing said, "stages" (most frequent first), "ends", "retries" and "latest". Empty when nothing was looked at today. */
    public synchronized Map<String, Object> today(Instant at) {
        var d = day(at); if (d.isEmpty()) return Map.of(); var m = new LinkedHashMap<String, Object>(part(d, "totals")); if (d.get("last") != null) { m.put("last", d.get("last")); m.put("lastAt", d.get("lastAt")); }
        m.put("stages", stages(d)); m.put("ends", counts(d, "ends")); m.put("retries", counts(d, "retries")); m.put("latest", d.get("latest") instanceof List<?> l ? List.copyOf(l) : List.of()); return m;
    }
    /** The kept days, newest first: every refusal, end and retry with its date. Read when somebody asks for it. */
    public synchronized Map<String, Object> history(int last, Instant at) {
        day(at); save(); var list = days(); if (list.isEmpty()) list = List.of(day); String first = Candles.day(at).minusDays(Math.max(1, Math.min(keep, last)) - 1L).toString();
        var refused = new ArrayList<Map<String, Object>>(); var ends = new ArrayList<Map<String, Object>>(); var retries = new ArrayList<Map<String, Object>>(); var shown = new ArrayList<String>();
        for (int i = list.size() - 1; i >= 0; i--) {
            String x = list.get(i); if (x.compareTo(first) < 0) break; var d = x.equals(day) ? now : read(ID + x); if (d == null || d.isEmpty()) continue; shown.add(x);
            for (var r : stages(d)) { r.put("day", x); refused.add(r); } for (var r : counts(d, "ends")) { r.put("day", x); ends.add(r); } for (var r : counts(d, "retries")) { r.put("day", x); retries.add(r); }
        }
        return Map.of("days", shown, "keepDays", keep, "refused", refused, "ends", ends, "retries", retries);
    }
}
