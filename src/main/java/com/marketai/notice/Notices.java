package com.marketai.notice;

import com.marketai.phase4.Journal;
import jakarta.annotation.PreDestroy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

/** The notification centre: keeps the last messages (also across a restart), never the same event twice, and pushes them to open pages. It only tells; it decides nothing. */
@Service
public class Notices {
    /** type groups them for the filter; tone: GOOD, BAD, WAIT or INFO; key: the event itself, so that it is told once. */
    public static final class Notice { public long id; public Instant at; public String type, tone, title, text, symbol, key; public boolean read; }
    public static final class State { public long next = 1; public List<Notice> items = new ArrayList<>(); }

    static final String STATE = "notices-v1"; static final int KEEP = 500, MAX_PAGES = 12;
    private final Journal journal; private State state = new State();
    private final List<SseEmitter> pages = new CopyOnWriteArrayList<>();
    /** Sending waits for the browser, so it never happens on the thread that found the event. */
    private final ExecutorService sender = Executors.newSingleThreadExecutor(r -> { var t = new Thread(r, "notices"); t.setDaemon(true); return t; });
    private boolean dirty;

    public Notices(Journal journal) {
        this.journal = journal;
        try { journal.load(STATE, State.class).ifPresent(s -> { if (s.items != null) state = s; }); } catch (RuntimeException ignored) { }
    }

    /** Returns false when this event was told before. */
    public synchronized boolean add(String type, String tone, String title, String text, String symbol, String key, Instant now) {
        if (key != null && state.items.stream().anyMatch(n -> key.equals(n.key))) return false;
        var n = new Notice(); n.id = state.next++; n.at = now; n.type = type; n.tone = tone; n.title = title; n.text = text == null ? "" : text.length() > 400 ? text.substring(0, 400) : text; n.symbol = symbol; n.key = key;
        state.items.add(n); while (state.items.size() > KEEP) state.items.remove(0);
        dirty = true; push("notice", n); return true;
    }

    /** Newest first. */
    public synchronized Map<String, Object> view(int limit) {
        var l = new ArrayList<>(state.items); Collections.reverse(l);
        return Map.of("unread", l.stream().filter(n -> !n.read).count(), "items", List.copyOf(l.subList(0, Math.min(limit, l.size()))));
    }
    public synchronized void readAll() { for (var n : state.items) n.read = true; dirty = true; }

    // ------------------------------------------------------------------ open pages
    public SseEmitter open() {
        var e = new SseEmitter(0L); // no time limit: the browser reconnects by itself when the line drops
        while (pages.size() >= MAX_PAGES) { var old = pages.remove(0); try { old.complete(); } catch (RuntimeException ignored) { } }
        pages.add(e); e.onCompletion(() -> pages.remove(e)); e.onTimeout(() -> pages.remove(e)); e.onError(x -> pages.remove(e));
        push("hello", Map.of("at", Instant.now().toString())); return e;
    }
    /** Tells open pages that something changed, so they fetch it. */
    public void changed(String what) { push("changed", Map.of("what", what)); }
    private void push(String event, Object data) {
        if (pages.isEmpty() || sender.isShutdown()) return;
        try { sender.execute(() -> { for (var p : pages) try { p.send(SseEmitter.event().name(event).data(data)); } catch (Exception e) { pages.remove(p); } }); } catch (RejectedExecutionException ignored) { }
    }

    @Scheduled(scheduler = "agents", initialDelay = 20_000, fixedDelay = 15_000)
    public void beat() {
        push("beat", Map.of("at", Instant.now().toString())); // finds closed pages
        synchronized (this) { if (dirty) { dirty = false; try { journal.save(STATE, state); } catch (RuntimeException ignored) { } } }
    }
    /** Open pages would hold up a stop of the app: let them go first. */
    @org.springframework.context.event.EventListener(org.springframework.context.event.ContextClosedEvent.class)
    public void closing() { for (var p : List.copyOf(pages)) try { p.complete(); } catch (RuntimeException ignored) { } pages.clear(); }
    @PreDestroy public void stop() { synchronized (this) { if (dirty) try { journal.save(STATE, state); } catch (RuntimeException ignored) { } } sender.shutdownNow(); pages.forEach(p -> { try { p.complete(); } catch (RuntimeException ignored) { } }); }
}
