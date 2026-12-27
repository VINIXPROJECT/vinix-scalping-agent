package com.marketai.flow;

import com.marketai.audit.Candles;
import com.marketai.phase4.Journal;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;

/** How far every stock was up or down, once per three minutes, for the picture of the day. Kept across a restart; only today's. A stretch the app did not see stays empty. */
@Service
public class DayPaths {
    public static final class State { public String day; public Map<String, Double[]> paths = new TreeMap<>(); }
    static final String STATE = "flow-paths-v1";
    static final int STEP = 3, SIZE = (Candles.CLOSE_MIN - Candles.OPEN_MIN) / STEP;

    private final Journal journal; private State state = new State(); private int last = -1;

    public DayPaths(Journal journal) {
        this.journal = journal;
        try { journal.load(STATE, State.class).ifPresent(s -> { if (s.day != null && s.paths != null) state = s; }); } catch (RuntimeException ignored) { }
    }

    public synchronized void add(Map<String, Double> change, Instant now) {
        int slot = (Candles.minuteOfDay(now) - Candles.OPEN_MIN) / STEP; if (slot < 0 || slot >= SIZE || Candles.minuteOfDay(now) < Candles.OPEN_MIN) return;
        String day = Candles.day(now).toString();
        if (!day.equals(state.day)) { state = new State(); state.day = day; last = -1; }
        change.forEach((k, v) -> { var p = state.paths.get(k); if (p == null || p.length != SIZE) state.paths.put(k, p = new Double[SIZE]); p[slot] = Math.round(v * 100) / 100.0; });
        if (slot != last) { last = slot; try { journal.save(STATE, state); } catch (RuntimeException ignored) { } }
    }

    /** The paths up to the last slot that was seen. */
    public synchronized Map<String, Object> view() {
        int end = 0; for (var p : state.paths.values()) for (int i = p.length - 1; i >= end; i--) if (p[i] != null) { end = i + 1; break; }
        var out = new TreeMap<String, List<Double>>(); final int n = end;
        state.paths.forEach((k, p) -> out.put(k, new ArrayList<>(Arrays.asList(p).subList(0, Math.min(n, p.length)))));
        var m = new LinkedHashMap<String, Object>(); m.put("day", state.day); m.put("step", STEP); m.put("size", SIZE); m.put("paths", out); return m;
    }
}
