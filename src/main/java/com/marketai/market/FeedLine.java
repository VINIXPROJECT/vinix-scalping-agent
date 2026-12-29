package com.marketai.market;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

/** Whether the one price line to Upstox stands, and when it last broke and came back. Told by the connection itself, not guessed from silence. */
public final class FeedLine {
    public interface Listener { void changed(boolean up, Instant at); }
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private boolean up; private Instant downAt, upAt; private String why; private int drops, returns; private java.time.LocalDate day;

    public void listen(Listener l) { listeners.add(l); }
    public void change(boolean nowUp, String reason, Instant at) {
        synchronized (this) {
            var d = com.marketai.audit.Candles.day(at); if (!d.equals(day)) { day = d; drops = returns = 0; }
            if (nowUp == up) return; up = nowUp;
            if (nowUp) { if (downAt != null) returns++; upAt = at; } else { downAt = at; why = reason == null || reason.isBlank() ? "no reason given" : reason; drops++; }
        }
        for (var l : listeners) try { l.changed(nowUp, at); } catch (RuntimeException ignored) { } // nobody can hold up the line
    }
    public synchronized Instant since() { return up ? upAt : null; }
    public synchronized boolean up() { return up; }
    public synchronized Map<String, Object> view() {
        var m = new LinkedHashMap<String, Object>(); m.put("up", up); m.put("downAt", downAt == null ? null : downAt.toString()); m.put("upAt", upAt == null ? null : upAt.toString()); m.put("why", why); m.put("drops", drops); m.put("returns", returns); return m;
    }
}
