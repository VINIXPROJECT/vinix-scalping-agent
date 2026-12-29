package com.marketai.phase4;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.*;

/**
 * What runs all the time tells here that it ran, and what went wrong. An error is always counted; the log gets one line per part, contract and kind of error in a minute, with the number of
 * errors left out since. It only listens: nothing waits for it and nothing is stopped by it.
 */
@Component
public class RunHealth {
    private static final class Part { Instant ok, failed, since; String reason, instrument, where; int failures, inRow; int every; java.time.LocalDate day; }
    private static final class Line { Instant at; int left; }
    private final Map<String, Part> parts = new TreeMap<>(); private final Map<String, Line> lines = new LinkedHashMap<>(16, .75f, true) { @Override protected boolean removeEldestEntry(Map.Entry<String, Line> e) { return size() > 500; } };
    private final int seconds; int written;
    public RunHealth() { this(60); }
    @org.springframework.beans.factory.annotation.Autowired public RunHealth(@Value("${health.log-seconds:60}") int seconds) { this.seconds = Math.max(1, seconds); }

    private Part part(String name, Instant now) { var p = parts.computeIfAbsent(name, k -> new Part()); var d = com.marketai.audit.Candles.day(now); if (!d.equals(p.day)) { p.day = d; p.failures = 0; } return p; }
    /** A full pass without an error. every = how many seconds later the next one is due, or 0. */
    public void ok(String name, int every) { ok(name, every, Instant.now()); }
    public synchronized void ok(String name, int every, Instant now) { var p = part(name, now); p.ok = now; p.every = every; p.inRow = 0; p.since = null; }
    public void fail(String name, String instrument, String where, Throwable e) { fail(name, instrument, where, e, Instant.now()); }
    public synchronized void fail(String name, String instrument, String where, Throwable e, Instant now) {
        var p = part(name, now); p.failed = now; p.failures++; p.inRow++; if (p.since == null) p.since = now; p.where = where; p.instrument = instrument; p.reason = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + (e.getMessage().length() > 200 ? e.getMessage().substring(0, 200) : e.getMessage()));
        var l = lines.computeIfAbsent(name + "|" + instrument + "|" + e.getClass().getName(), k -> new Line()); if (l.at != null && l.at.plusSeconds(seconds).isAfter(now)) { l.left++; return; }
        written++; org.slf4j.LoggerFactory.getLogger(RunHealth.class).warn("part={} instrument={} step={} error={} leftOut={}", name, instrument, where, p.reason, l.left, e); l.at = now; l.left = 0;
    }
    /** One line for every part: OK, FAILING (its last pass had an error) or LATE (no full pass for three times as long as it should take; only while the market is open). */
    public synchronized List<Map<String, Object>> view(Instant now, boolean open) {
        var out = new ArrayList<Map<String, Object>>();
        for (var e : parts.entrySet()) {
            var p = e.getValue(); part(e.getKey(), now); boolean late = open && p.every > 0 && p.ok != null && p.ok.plusSeconds(Math.max(60, 3L * p.every)).isBefore(now); var m = new LinkedHashMap<String, Object>();
            m.put("part", e.getKey()); m.put("state", p.inRow > 0 ? "FAILING" : late ? "LATE" : "OK"); m.put("lastOk", p.ok == null ? null : p.ok.toString()); m.put("failuresToday", p.failures); m.put("lastFailure", p.failed == null ? null : p.failed.toString()); m.put("reason", p.reason); m.put("instrument", p.instrument); m.put("where", p.where); m.put("failingSince", p.since == null ? null : p.since.toString()); out.add(m);
        }
        return out;
    }
}
