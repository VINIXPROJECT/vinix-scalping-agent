package com.marketai.flow;

import com.marketai.audit.Candles;
import com.marketai.phase4.Journal;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;

/** Every set of settings the order-flow rules ran with, by a short name, with its first and last day. Results are only compared inside one set: other settings make other trades. */
public final class FlowConfigs {
    static final String ID = "flow-configs"; public static final String BEFORE = "before settings were recorded";
    private final Journal journal; private Map<String, Map<String, Object>> all; private String text, id;
    public FlowConfigs(Journal journal) { this.journal = journal; }

    /** The same settings always give the same name, also after a restart. */
    public static String name(String settings) {
        try { var h = java.security.MessageDigest.getInstance("SHA-256").digest(settings.getBytes(StandardCharsets.UTF_8)); return "S-" + HexFormat.of().formatHex(h, 0, 3); } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    @SuppressWarnings("unchecked") private void load() {
        if (all != null) return; all = new LinkedHashMap<>();
        try { if (journal != null) journal.load(ID, Map.class).ifPresent(m -> ((Map<Object, Object>) m).forEach((k, v) -> { if (v instanceof Map<?, ?> x) all.put(String.valueOf(k), new LinkedHashMap<>((Map<String, Object>) x)); })); } catch (RuntimeException e) { warn(e); }
    }
    /** Called on every trading look: names the settings in force and remembers that they were used today. */
    public synchronized String use(String settings, Instant now) {
        load(); if (!settings.equals(text)) { text = settings; id = name(settings); } String day = Candles.day(now).toString(); var m = all.get(id);
        if (m == null) { m = new LinkedHashMap<>(); m.put("from", day); m.put("settings", settings); all.put(id, m); } if (day.equals(m.get("to"))) return id;
        m.put("to", day); try { if (journal != null) journal.save(ID, all); } catch (RuntimeException e) { warn(e); } return id;
    }
    public synchronized String current() { return id; }
    public synchronized Map<String, Map<String, Object>> view() { load(); var m = new LinkedHashMap<String, Map<String, Object>>(); all.forEach((k, v) -> m.put(k, Map.copyOf(v))); return m; }
    private static void warn(RuntimeException e) { org.slf4j.LoggerFactory.getLogger(FlowConfigs.class).warn("The order-flow settings could not be recorded: {}", e.getMessage()); }
}
