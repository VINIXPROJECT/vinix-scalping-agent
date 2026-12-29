package com.marketai.flow;

import java.time.Instant;
import java.util.*;

/**
 * A signal that was good but met a short gap in the data (an old price, a stream that has just come back) is kept for a moment and asked again, instead of being lost with its candle.
 * The window counts from the signal itself, so asking again never makes an old signal look new. One signal per index.
 */
public final class FlowRetry<T> {
    /** How long a signal stays valid, and how long the research looks wait for data before they go on without it. */
    public static final int WINDOW = 90, LOOK = 40;
    public record Held<T>(T signal, String why, Instant since) {
        public boolean expired(Instant now) { return !now.isBefore(since.plusSeconds(WINDOW)); }
    }
    private final Map<String, Held<T>> held = new HashMap<>();
    private final Map<String, Instant> waiting = new HashMap<>();

    /** A signal is not kept for a warm-up that cannot be over in time: three minutes of fresh prices never fit into what is left of its window. */
    public static boolean hopeless(FlowBoard.EntryFlow e, Instant since, Instant now) {
        if (e == null || e.quality() == null || !Set.of("WARMING_UP", "RECOVERING").contains(String.valueOf(e.problem()))) return false;
        return now.plusSeconds(FlowTracker.WARM_SECONDS - e.quality().warmSeconds()).isAfter(since.plusSeconds(WINDOW));
    }
    /** False when the signal is already too old to be kept. */
    public synchronized boolean hold(String key, T signal, String why, Instant since, Instant now) {
        var h = new Held<>(signal, why, since); if (h.expired(now)) return false; held.put(key, h); return true;
    }
    /** Removes and returns what was kept, also when it has run out: the caller says why it was dropped. */
    public synchronized Held<T> take(String key) { return held.remove(key); }
    /** A look without a signal: true = wait for the data a little longer. Starts counting at the first problem, also across candles. */
    public synchronized boolean waitForData(String key, String problem, Instant now) {
        if (!FlowScalper.temporary(problem)) { waiting.remove(key); return false; }
        if (now.isBefore(waiting.computeIfAbsent(key, k -> now).plusSeconds(LOOK))) return true;
        waiting.remove(key); return false;
    }
}
