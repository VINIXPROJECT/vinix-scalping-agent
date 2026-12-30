package com.marketai.commodity;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

/**
 * Claude as the decider of the commodity desk (when the dashboard switch says Claude). It is asked only about a setup that already passed every rule and risk check,
 * and it can only say TAKE or SKIP: it never changes the entry, stop, target or size, and the exits run without it. No answer, a late answer or an unclear answer = SKIP.
 * One question per cross. The question goes out on its own thread, so the desk never waits; the desk checks for answers every few seconds and then runs every check again.
 */
final class CommodityClaude {
    enum State { WAITING, TAKE, SKIP, NO_ANSWER }
    static final class Verdict {
        final String key, commodity; final int side; final EmaFibStrategy.Decision decision; final Instant asked; volatile State state = State.WAITING; volatile String reason = "Asked Claude"; volatile Double confidence; volatile Instant answered; volatile boolean done;
        Verdict(String key, String commodity, int side, EmaFibStrategy.Decision d, Instant asked) { this.key = key; this.commodity = commodity; this.side = side; this.decision = d; this.asked = asked; }
    }
    static final double MIN_CONFIDENCE = 0.5;
    private final BooleanSupplier on; private final Function<Object, JsonNode> ask; private final Executor run; private final int seconds; private final Clock clock;
    private final Map<String, Verdict> all = new ConcurrentHashMap<>();

    CommodityClaude(BooleanSupplier on, Function<Object, JsonNode> ask, Executor run, int seconds, Clock clock) { this.on = on; this.ask = ask; this.run = run; this.seconds = seconds; this.clock = clock; }
    static CommodityClaude off() { return new CommodityClaude(() -> false, x -> null, Runnable::run, 45, Clock.systemUTC()); }

    boolean on() { try { return on.getAsBoolean(); } catch (RuntimeException e) { return false; } }
    Verdict get(String key) { return all.get(key); }

    /** Sends the question once per key and returns at once. */
    Verdict ask(String key, String commodity, EmaFibStrategy.Decision d, Map<String, Object> data, Instant now) {
        boolean[] fresh = {false}; var v = all.computeIfAbsent(key, x -> { fresh[0] = true; return new Verdict(key, commodity, d.side(), d, now); });
        if (fresh[0]) run.execute(() -> answer(v, data));
        while (all.size() > 200) all.keySet().stream().min(Comparator.comparing(x -> all.get(x).asked)).ifPresent(all::remove);
        return v;
    }
    private void answer(Verdict v, Map<String, Object> data) {
        JsonNode r = null; try { r = ask.apply(data); } catch (RuntimeException e) { v.reason = "Claude could not be asked: " + e.getClass().getSimpleName(); }
        v.answered = clock.instant(); if(!v.answered.isBefore(v.asked.plusSeconds(seconds)) || !on()) {v.state=State.NO_ANSWER;v.reason="Expired or provider changed";return;} read(v, r); // an answer after the time limit finds the question closed and changes nothing
    }
    /** TAKE needs the word TAKE and a confidence of at least 0.5; everything else is a no. */
    static void read(Verdict v, JsonNode r) {
        if (v.state != State.WAITING) return;
        if (r == null || !r.isObject()) { if (v.reason.equals("Asked Claude")) v.reason = "No answer from Claude (daily limit, key or network)"; v.state = State.NO_ANSWER; return; }
        String d = r.path("decision").asText("").trim().toUpperCase(Locale.ROOT); double c = r.path("confidence").asDouble(Double.NaN); String why = r.path("reason").asText("").trim();
        v.confidence = Double.isFinite(c) ? c : null; v.reason = why.isEmpty() ? "No reason given" : why.length() > 300 ? why.substring(0, 300) : why;
        v.state = d.equals("TAKE") && Double.isFinite(c) && c >= MIN_CONFIDENCE && c <= 1 && r.path("confidence").isNumber() ? State.TAKE : d.equals("TAKE") ? State.SKIP : d.equals("SKIP") ? State.SKIP : State.NO_ANSWER;
        if (d.equals("TAKE") && v.state == State.SKIP) v.reason = String.format(Locale.ROOT, "Claude said take, but only %.0f%% sure (needs %.0f%%): %s", (Double.isFinite(c) ? c : 0) * 100, MIN_CONFIDENCE * 100, v.reason);
    }
    /** Answers to act on now, and questions that waited too long (they become a no). Each is handed out once. */
    List<Verdict> due(Instant now) {
        var out = new ArrayList<Verdict>();
        for (var v : all.values()) {
            if (v.done) continue;
            if ((v.state == State.WAITING && !now.isBefore(v.asked.plusSeconds(seconds))) || (v.answered!=null&&!v.answered.isBefore(v.asked.plusSeconds(seconds)))) { v.state = State.NO_ANSWER; v.reason = "Claude did not answer within " + seconds + " seconds"; }
            if (v.state != State.WAITING) { v.done = true; out.add(v); }
        }
        return out;
    }
    List<Map<String, Object>> view() {
        return all.values().stream().sorted(Comparator.comparing((Verdict v) -> v.asked).reversed()).limit(20)
                .map(v -> CommodityDesk.mapOf("commodity", v.commodity, "side", v.side, "asked", v.asked, "answered", v.answered, "state", v.state.name(), "confidence", v.confidence, "reason", v.reason)).toList();
    }
}
