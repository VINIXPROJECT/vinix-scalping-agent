package com.marketai.strategy;

import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

/**
 * One implied volatility per index and day (the options nearest the money, the last value seen that day), kept for a year. After MIN_DAYS days it can say
 * whether today's options are cheap or dear compared with their own past. Until then it says nothing.
 */
@Service
public class IvHistory {
    public static final int MIN_DAYS = 20, KEEP = 260;
    private static final String KEY = "iv-history-v1";
    record Saved(Map<String, TreeMap<String, Double>> byIndex) {}
    private final com.marketai.phase4.Journal journal;
    private final Map<String, TreeMap<String, Double>> byIndex = new HashMap<>();
    private Instant savedAt = Instant.EPOCH;

    public IvHistory(com.marketai.phase4.Journal journal) {
        this.journal = journal;
        try { if (journal != null) journal.load(KEY, Saved.class).ifPresent(s -> { if (s.byIndex() != null) byIndex.putAll(s.byIndex()); }); } catch (RuntimeException ignored) { }
    }

    public synchronized void record(String index, LocalDate day, double iv, Instant now) {
        if (!(iv > 0) || !Double.isFinite(iv)) return;
        var m = byIndex.computeIfAbsent(index, k -> new TreeMap<>());
        boolean first = m.put(day.toString(), iv) == null;
        while (m.size() > KEEP) m.pollFirstEntry();
        if (first || Duration.between(savedAt, now).toMinutes() >= 10) {
            savedAt = now;
            try { if (journal != null) journal.save(KEY, new Saved(new HashMap<>(byIndex))); } catch (RuntimeException ignored) { }
        }
    }

    public synchronized int days(String index) { var m = byIndex.get(index); return m == null ? 0 : m.size(); }

    /** Share of the earlier days whose volatility was lower than this, 0-100, or null while there are fewer than MIN_DAYS of them. */
    public synchronized Double percentile(String index, LocalDate today, double iv) {
        var m = byIndex.get(index);
        if (m == null || !(iv > 0)) return null;
        var past = m.headMap(today.toString()).values();
        return past.size() < MIN_DAYS ? null : 100.0 * past.stream().filter(v -> v < iv).count() / past.size();
    }
}
