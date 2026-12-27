package com.marketai.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/**
 * The investment analyst. For a stock the price screen shortlisted it checks fundamentals and news and answers BUY, WATCH or AVOID.
 * With an Anthropic key it searches the web itself (profits, debt, promoter pledging, recent news, regulatory flags). With only an OpenAI key it
 * judges from the numbers alone and says so. It never changes a price level: stop and targets come from the chart in code; its own
 * long-term target is shown as an estimate, only when it is above the price.
 */
@Service
public class InvestAi {
    public record Verdict(String verdict, int confidence, String thesis, List<String> risks, String fundamentals, double longTarget, String horizon, boolean webChecked) {
        public boolean buy(int minConfidence) { return "BUY".equals(verdict) && confidence >= minConfidence; }
    }

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final String RULES = """
            You are a careful, long-only equity analyst for Indian listed companies (NSE). You are given the numbers of a stock that passed a price and volume screen.
            Your job is to decide whether it is worth investing in now, or not. Most shortlisted stocks should NOT be a BUY.
            Check, using web search when you can: latest quarterly results and profit trend, debt, promoter holding and pledging, any SEBI, exchange or auditor action,
            ASM or GSM surveillance listing, big recent news, and whether the business is real and growing.
            BUY only when the chart AND the business both look good and nothing alarming turns up. Evidence thin, loss-making with no clear turnaround,
            governance doubts, a recent pump on news or tips: answer AVOID or WATCH. For a penny stock be stricter: these fail often and trade thinly.
            Never invent a number. If you could not find something, say so. Do not change the price levels given: they come from the chart.
            Respond with one JSON object only: {"verdict":"BUY|WATCH|AVOID","confidence":0-100,"thesis":"max 2 short sentences","risks":["max 3 short items"],
            "fundamentals":"one short sentence on profit, debt, promoter holding","longTarget":number or 0,"horizon":"for example 12-24 months"}.
            longTarget is your own estimate of a price this stock could reach over the horizon if the business keeps growing; 0 when you cannot justify one.""";

    private final ObjectMapper json;
    private final String anthropicKey, anthropicModel, openaiKey, openaiModel;
    private final int maxCallsPerDay;
    private WebClient claude, openai;
    private LocalDate day = LocalDate.now(IST);
    private int calls;
    private volatile String lastError = "";

    public InvestAi(ObjectMapper json,
                    @Value("${anthropic.api-key:}") String anthropicKey, @Value("${anthropic.model:claude-opus-5-6}") String anthropicModel,
                    @Value("${openai.api-key:}") String openaiKey, @Value("${openai.model:gpt-4.1-mini}") String openaiModel,
                    @Value("${invest.max-ai-calls-per-day:40}") int maxCallsPerDay) {
        this.json = json;
        this.anthropicKey = anthropicKey == null ? "" : anthropicKey.trim(); this.anthropicModel = anthropicModel;
        this.openaiKey = openaiKey == null ? "" : openaiKey.trim(); this.openaiModel = openaiModel;
        this.maxCallsPerDay = maxCallsPerDay;
    }

    public boolean configured() { return !anthropicKey.isEmpty() || !openaiKey.isEmpty(); }
    public boolean webSearch() { return !anthropicKey.isEmpty(); }
    public String lastError() { return lastError; }
    public synchronized int callsToday() { return day.equals(LocalDate.now(IST)) ? calls : 0; }
    public int maxCallsPerDay() { return maxCallsPerDay; }

    private synchronized boolean take() {
        var d = LocalDate.now(IST);
        if (!d.equals(day)) { day = d; calls = 0; }
        if (maxCallsPerDay > 0 && calls >= maxCallsPerDay) return false;
        calls++;
        return true;
    }

    /** Null when the AI is not set up, the daily limit is reached, or the call failed (see lastError). */
    public Verdict assess(Map<String, Object> facts, boolean penny) {
        if (!configured()) { lastError = "No AI key set (ANTHROPIC_API_KEY or OPENAI_API_KEY)."; return null; }
        if (!take()) { lastError = "Daily limit for stock research reached (" + maxCallsPerDay + "); it resets tomorrow."; return null; }
        try {
            String user = "Date: " + LocalDate.now(IST) + (penny ? "\nThis is a PENNY STOCK candidate: the question is whether it could plausibly multiply over 1 to 2 years." : "\nThis is a quality uptrend candidate: the question is whether to invest now for weeks to months.")
                    + "\nScreen data (INR, from daily candles):\n" + json.writeValueAsString(facts);
            if (!anthropicKey.isEmpty()) {
                try { return parse(callClaude(user), true); }
                catch (IllegalStateException e) {
                    // the answer had no JSON verdict (often cut short after web searches): ask once more, counted as a call
                    if (!String.valueOf(e.getMessage()).startsWith("no JSON") || !take()) throw e;
                    return parse(callClaude(user), true);
                }
            }
            return parse(callOpenAi(user), false);
        } catch (Exception e) {
            lastError = String.valueOf(e.getMessage());
            return null;
        }
    }

    private String callClaude(String user) {
        if (claude == null) claude = AiHttp.client("https://api.anthropic.com/v1");
        Map<?, ?> resp;
        try {
            resp = postClaude(user, true);
        } catch (RuntimeException e) {
            // web search not enabled for this key or organisation: judge from the numbers instead
            resp = postClaude(user + "\n(Web search is not available: judge from the numbers and say so.)", false);
        }
        var texts = new ArrayList<String>();
        if (resp != null && resp.get("content") instanceof List<?> parts)
            for (Object p : parts) if (p instanceof Map<?, ?> m && "text".equals(m.get("type"))) texts.add(String.valueOf(m.get("text")));
        for (int i = texts.size() - 1; i >= 0; i--) if (jsonObject(texts.get(i)) != null && texts.get(i).contains("verdict")) return texts.get(i);
        throw new IllegalStateException("no JSON verdict in the answer");
    }

    private Map<?, ?> postClaude(String user, boolean tools) {
        var body = ClaudeApi.body(anthropicModel, RULES, user, 4000, "medium");
        if (tools) body.put("tools", List.of(Map.of("type", "web_search_20250305", "name", "web_search", "max_uses", 4)));
        return AiHttp.withRetry(() -> claude.post().uri("/messages").header("x-api-key", anthropicKey).header("anthropic-version", "2023-06-01")
                .bodyValue(body).retrieve().bodyToMono(Map.class).block(Duration.ofSeconds(180)), 2000);
    }

    private String callOpenAi(String user) {
        if (openai == null) openai = AiHttp.client("https://api.openai.com/v1");
        var body = new LinkedHashMap<String, Object>();
        body.put("model", openaiModel); body.put("temperature", 0.2); body.put("max_completion_tokens", 900);
        body.put("response_format", Map.of("type", "json_object"));
        body.put("messages", List.of(Map.of("role", "system", "content", RULES + "\nYou have no web access: judge from the numbers only and say so."), Map.of("role", "user", "content", user)));
        Map<?, ?> resp = AiHttp.withRetry(() -> openai.post().uri("/chat/completions").headers(h -> h.setBearerAuth(openaiKey)).bodyValue(body)
                .retrieve().bodyToMono(Map.class).block(Duration.ofSeconds(60)), 1500);
        return String.valueOf(((Map<?, ?>) ((Map<?, ?>) ((List<?>) resp.get("choices")).get(0)).get("message")).get("content"));
    }

    Verdict parse(String text, boolean web) throws Exception {
        String j = jsonObject(text);
        if (j == null) throw new IllegalStateException("no JSON in the answer");
        return parse(json.readTree(j), web);
    }

    /** Pure: tolerant of missing fields; an unknown verdict counts as AVOID. */
    public static Verdict parse(JsonNode n, boolean web) {
        String v = n.path("verdict").asText("AVOID").trim().toUpperCase(Locale.ROOT);
        if (!v.equals("BUY") && !v.equals("WATCH") && !v.equals("AVOID")) v = "AVOID";
        int conf = Math.max(0, Math.min(100, n.path("confidence").asInt(0)));
        var risks = new ArrayList<String>();
        if (n.path("risks").isArray()) for (JsonNode r : n.path("risks")) { String s = r.asText("").trim(); if (!s.isEmpty() && risks.size() < 3) risks.add(clip(s, 140)); }
        return new Verdict(v, conf, clip(n.path("thesis").asText(""), 300), risks, clip(n.path("fundamentals").asText(""), 200),
                Math.max(0, n.path("longTarget").asDouble(0)), clip(n.path("horizon").asText(""), 40), web);
    }

    static String clip(String s, int max) { return s.length() <= max ? s : s.substring(0, max - 1) + "…"; }

    /** The outermost {...} in a model answer (it may be wrapped in prose or a code fence). */
    static String jsonObject(String s) {
        if (s == null) return null;
        int a = s.indexOf('{'), b = s.lastIndexOf('}');
        return a >= 0 && b > a ? s.substring(a, b + 1) : null;
    }
}
