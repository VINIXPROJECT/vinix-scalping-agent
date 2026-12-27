package com.marketai.ai;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What a request to Claude looks like and how its answer is read, in one place. Current Claude models always think first, and the thinking counts towards max_tokens:
 * a small max_tokens cuts the answer off before it starts. So every request gets room to think on top of the room for its answer; only what is used is paid for.
 * They also refuse temperature, and the first part of an answer can be a thinking part, so the text parts are looked up by type. Pure, except for remembering
 * which models know no effort setting.
 */
public final class ClaudeApi {
    private ClaudeApi() {}

    /** The kinds of work: which of the two models, how hard to think, and how long to wait. */
    public enum Job {
        SCALPER(true, "medium", 75, "Scalper"), // the scalper itself stops waiting after ai.scalper.answer-seconds
        QUICK(true, "low", 30, "Stock picker and market labels"),
        WATCH(true, "medium", 45, "Exit watch, Hunter and trade lessons"),
        JUDGE(false, "medium", 60, "Judge, research desk, own ideas and Scout"),
        PLANNER(false, "high", 180, "Morning strategy, rule research and reports");
        public final boolean fast; public final String effort, label; public final int seconds;
        Job(boolean fast, String effort, int seconds, String label) { this.fast = fast; this.effort = effort; this.seconds = seconds; this.label = label; }
    }

    private static final Set<String> NO_EFFORT = ConcurrentHashMap.newKeySet();

    static int roomToThink(String effort) { return switch (effort == null ? "" : effort) { case "low" -> 3000; case "high", "xhigh", "max" -> 20000; default -> 8000; }; }

    /** answerTokens = the room the visible answer needs. */
    public static Map<String, Object> body(String model, String system, String user, int answerTokens, String effort) {
        var b = new LinkedHashMap<String, Object>();
        b.put("model", model);
        b.put("max_tokens", (int) Math.ceil(answerTokens * 1.35) + roomToThink(effort));
        b.put("system", system);
        b.put("messages", List.of(Map.of("role", "user", "content", user)));
        if (effort != null && !NO_EFFORT.contains(model)) b.put("output_config", Map.of("effort", effort));
        return b;
    }

    /** True when the error says this model has no effort setting; the next body() for it leaves the setting out, so the caller can simply ask again. */
    public static boolean effortRefused(String model, int status, String errorBody) {
        if (status != 400 || errorBody == null || !(errorBody.contains("effort") || errorBody.contains("output_config"))) return false;
        return NO_EFFORT.add(model);
    }

    /** All text parts together; thinking and tool parts are skipped. */
    public static String text(Map<?, ?> response) {
        var sb = new StringBuilder();
        if (response != null && response.get("content") instanceof List<?> parts)
            for (Object p : parts) if (p instanceof Map<?, ?> m && "text".equals(m.get("type")) && m.get("text") != null) sb.append(m.get("text"));
        return sb.toString();
    }

    public static boolean cutOff(Map<?, ?> response) { return response != null && "max_tokens".equals(response.get("stop_reason")); }
    public static boolean refused(Map<?, ?> response) { return response != null && "refusal".equals(response.get("stop_reason")); }

    /** Today's score of one kind of work. */
    static final class Stat {
        int asked, answered, cutOff, failed; double seconds; String last = "", model = "", effort = "";
        final Deque<Double> recent = new ArrayDeque<>();
        void time(double s) { recent.addLast(s); while (recent.size() > 6) recent.removeFirst(); }
        /** Three of the last six answers took longer than this. */
        boolean slow(double limit) { return recent.stream().filter(s -> s > limit).count() >= 3; }
    }
}
