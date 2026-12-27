package com.marketai.ai;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Locale;
import java.util.Set;

/**
 * The research desk's verdict on one trade: a bull researcher, a bear researcher, a market analyst, a news analyst and a portfolio manager.
 * The portfolio manager can only let the trade go ahead, shrink it or skip it. It can never raise the size, move a stop or loosen any limit,
 * and a major news risk is turned into a smaller size by code even if the AI said "proceed".
 */
public record Desk(Side bull, Side bear, Market market, News news, Manager manager) {
    public record Side(String text, double strength) {}
    public record Market(String view, String note) {}
    public record News(String tone, String risk, String note) {}
    public record Manager(String decision, double sizeFraction, String reason) {}

    static final Set<String> VIEWS = Set.of("BULLISH", "BEARISH", "NEUTRAL", "VOLATILE");
    static final Set<String> TONES = Set.of("POSITIVE", "NEGATIVE", "NEUTRAL", "MIXED");
    static final Set<String> RISKS = Set.of("NONE", "MINOR", "MAJOR");
    static final Set<String> DECISIONS = Set.of("PROCEED", "SHRINK", "SKIP");

    /** null when the answer is missing or the manager's decision is not one of the three allowed words. */
    static Desk parse(JsonNode r) {
        if (r == null) return null;
        String decision = word(r.path("manager").path("decision"), DECISIONS, null);
        if (decision == null) return null;
        double size = clamp(r.path("manager").path("sizeFraction").asDouble(1), 0.25, 1);
        var bull = new Side(clip(r.path("bull").path("case").asText(""), 300), clamp(r.path("bull").path("strength").asDouble(0.5), 0, 1));
        var bear = new Side(clip(r.path("bear").path("case").asText(""), 300), clamp(r.path("bear").path("strength").asDouble(0.5), 0, 1));
        var market = new Market(word(r.path("market").path("view"), VIEWS, "NEUTRAL"), clip(r.path("market").path("note").asText(""), 240));
        var news = new News(word(r.path("news").path("tone"), TONES, "NEUTRAL"), word(r.path("news").path("risk"), RISKS, "NONE"), clip(r.path("news").path("note").asText(""), 240));
        String reason = clip(r.path("manager").path("reason").asText(""), 300);
        // code, not the AI, has the last word on a major news risk: the trade goes ahead at half size at most
        if (news.risk().equals("MAJOR") && decision.equals("PROCEED")) { decision = "SHRINK"; size = Math.min(size, 0.5); }
        if (news.risk().equals("MAJOR") && decision.equals("SHRINK")) size = Math.min(size, 0.5);
        return new Desk(bull, bear, market, news, new Manager(decision, decision.equals("PROCEED") ? 1 : size, reason));
    }

    /** The judge's verdict after the desk has had its say. Only ever skips or shrinks. */
    public AiTrader.Judgement applyTo(AiTrader.Judgement j) {
        if (j == null || !j.take()) return j;
        String d = manager.decision();
        if (d.equals("SKIP")) return new AiTrader.Judgement(false, j.confidence(), j.sizeFraction(), j.stop(), j.target(), "Desk: " + manager.reason(), j.target1(), j.target2());
        if (d.equals("SHRINK")) {
            double size = Math.min(j.sizeFraction(), manager.sizeFraction());
            return new AiTrader.Judgement(true, j.confidence(), size, j.stop(), j.target(), j.reason() + " | Desk: " + manager.reason(), j.target1(), j.target2());
        }
        return j;
    }

    public String oneLine() {
        return String.format(Locale.ROOT, "%s%s: %s", manager.decision(), manager.decision().equals("SHRINK") ? String.format(Locale.ROOT, " to %.0f%%", manager.sizeFraction() * 100) : "", manager.reason());
    }

    private static String word(JsonNode n, Set<String> allowed, String fallback) {
        String s = n.asText("").trim().toUpperCase(Locale.ROOT);
        return allowed.contains(s) ? s : fallback;
    }

    private static double clamp(double v, double lo, double hi) { return Double.isNaN(v) ? lo : Math.max(lo, Math.min(hi, v)); }

    private static String clip(String s, int n) {
        s = s == null ? "" : s.replace('\n', ' ').trim();
        return s.length() <= n ? s : s.substring(0, n - 1) + "…";
    }
}
