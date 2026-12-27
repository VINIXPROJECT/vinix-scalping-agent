package com.marketai.crew;

import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;

/**
 * The crew's shared notice board: what each of the twelve agents (seven crew members and the five-member research desk) last did, and one "trace" per candidate trade that lists every agent's
 * verdict in order (the "Why this trade?" checklist). Held in memory only; it is a view, never an input to any decision.
 */
@Service
public class CrewBoard {
    public static final List<String> AGENTS = List.of("Scout", "Strategist", "Hunter", "Analyst", "Guardian", "Executioner", "Chronicler");
    /** The research desk: five more members that look at a trade the Analyst would take. */
    public static final List<String> DESK = List.of("Bull researcher", "Bear researcher", "Market analyst", "News analyst", "Portfolio manager");
    public static final int MAX_TRACES = 30;

    /** verdict: OK, WARN, BLOCK or INFO. */
    public record Step(String agent, String verdict, String text) {}
    public record Trace(String id, Instant at, String underlying, String contract, String outcome, List<Step> steps) {}
    public record Beat(Instant at, String text) {}

    private final Map<String, Beat> beats = new LinkedHashMap<>();
    private final Deque<Trace> traces = new ArrayDeque<>();

    public synchronized void beat(String agent, String text) {
        if (!(AGENTS.contains(agent) || DESK.contains(agent)) || text == null) return;
        beats.put(agent, new Beat(Instant.now(), clip(text, 240)));
    }

    public synchronized Beat beatOf(String agent) { return beats.get(agent); }

    public synchronized void add(Trace t) {
        traces.addFirst(t);
        while (traces.size() > MAX_TRACES) traces.removeLast();
    }

    public synchronized List<Trace> traces() { return List.copyOf(traces); }

    public static Step step(String agent, String verdict, String text) { return new Step(agent, verdict, clip(text, 300)); }

    static String clip(String s, int n) {
        if (s == null) return "";
        s = s.replace('\n', ' ').trim();
        return s.length() <= n ? s : s.substring(0, n - 1) + "…";
    }
}
