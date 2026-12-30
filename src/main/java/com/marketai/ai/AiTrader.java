package com.marketai.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/**
 * The AI trader (Claude or OpenAI; ai.trader.provider = AUTO picks Claude when ANTHROPIC_API_KEY is set). Two jobs:
 *  1. JUDGE: for a rule signal that passed the audit, decide TAKE or SKIP, a size fraction (25-100% of the planned
 *     size) and optionally tighter stop/target levels.
 *  2. IDEAS: every few minutes, read a compact snapshot of the watched underlyings and propose its own trades
 *     (direction, stop, target on the underlying, time limit).
 * Modes: OFF; SHADOW (decisions are only followed by the no-money forward test); LIVE (decisions place real orders,
 * but each part only once its own shadow record has proved itself). Everything the AI returns is validated in code;
 * the pre-trade audit, risk limits and live-orders switch can never be overridden by it.
 */
@Service
public class AiTrader {
    public enum Mode { OFF, SHADOW, LIVE }

    /** target1 / target2: the AI's two profit levels (advice for booking part, then the rest); may be null. */
    public record Judgement(boolean take, double confidence, double sizeFraction, Double stop, Double target, String reason, Double target1, Double target2) {
        public Judgement(boolean take, double confidence, double sizeFraction, Double stop, Double target, String reason) {
            this(take, confidence, sizeFraction, stop, target, reason, null, null);
        }
    }

    public record Idea(String underlying, String direction, double stop, double target, int timeStopMinutes, double confidence, String reason) {}

    public record Decision(Instant at, String kind, String underlying, String outcome, String reason, String group) {}

    private static final Set<String> INDEX_NAMES = Set.of("NIFTY", "NIFTY 50", "BANKNIFTY", "NIFTY BANK", "SENSEX", "FINNIFTY", "MIDCPNIFTY");
    private volatile String focus = "indices";

    /** The group in focus now ("indices" or "stocks"); used to file decisions that name no underlying (for example "no ideas"). */
    public void setFocus(String f) { if ("indices".equals(f) || "stocks".equals(f)) focus = f; }

    static String groupOf(String underlying, String focus) {
        if (underlying == null || underlying.isBlank() || "-".equals(underlying.trim())) return focus;
        return INDEX_NAMES.contains(underlying.trim().toUpperCase(Locale.ROOT)) ? "indices" : "stocks";
    }

    /** Per-part shadow record and whether that part may trade live. */
    public record Readiness(String part, int closed, double winRatePct, double avgR, double totalPnlInr, boolean ready, String why) {}

    private record Saved(Mode mode) {}

    public static final String TOOK = "AI took", SKIPPED = "AI skipped", IDEA = "AI idea", BIG = "AI idea (too big)", SCALP = "AI scalp", SCALP_BIG = "AI scalp (too big)";
    /** True for the AI's own ideas, whether sized for the risk limit or paper-only: they never feed the rule guard. */
    public static final String WATCH_PREFIX = "Watch: ", TIER2_PREFIX = "Second tier: ", EXPIRY_PREFIX = "Expiry day: ", EXPIRY_LIVE_PREFIX = "Expiry live: ", FILTERED_PREFIX = "Filtered: ", CREW_SKIP_PREFIX = "Crew AI skip: ", CREW_PICK_PREFIX = "Crew AI pick: ", CREW_PASSED_PREFIX = "Crew AI passed over: ";
    /** What Claude would have bought on a snapshot the local scalper also judged (AI_TRADER_PROVIDER=HYBRID with the comparison on). Followed on paper, scored in pairs, never counted as a trade. */
    public static final String COMPARE = "Compare: Claude scalp";
    /** Paper tests of new rules (signal/SignalDesk): each has its own record and is left out of every other count. */
    public static final String LAB_PREFIX = "Lab: ", LAB_VWAP = LAB_PREFIX + "VWAP scalp", LAB_EMA = LAB_PREFIX + "EMA crossover", LAB_CROSS = LAB_PREFIX + "Golden / Death Cross", LAB_RULES = LAB_PREFIX + "Scalp rule sets";
    /** The second paper scalper (flow/FlowScalper): same rules plus order flow. Compared with the first one in a table of its own, left out of every other count. */
    public static final String FLOW_SCALP = "Order-flow scalp (test)";
    /** Paper-only labels: the AI's own ideas and the untested watch / second-tier rules. They never count toward live trading or the rule guard. */
    public static boolean isIdea(String strategy) {
        return IDEA.equals(strategy) || BIG.equals(strategy) || SCALP.equals(strategy) || SCALP_BIG.equals(strategy)
                || (strategy != null && (strategy.startsWith(WATCH_PREFIX) || strategy.startsWith(TIER2_PREFIX) || strategy.startsWith(EXPIRY_PREFIX) || strategy.startsWith(EXPIRY_LIVE_PREFIX) || strategy.startsWith(FILTERED_PREFIX) || strategy.startsWith(CREW_SKIP_PREFIX) || strategy.startsWith(CREW_PICK_PREFIX) || strategy.startsWith(CREW_PASSED_PREFIX) || strategy.equals(COMPARE) || strategy.equals(FLOW_SCALP) || strategy.startsWith(LAB_PREFIX)));
    }
    public static final int MIN_SHADOW_TRADES = 20;
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private static final String RULES = """
            You are a disciplined intraday options trader for Indian index and F&O stock options (NSE/BSE).
            Use ONLY the data supplied. Never invent prices. Capital protection comes first: when the evidence is mixed,
            weak, late in the day, or against the higher-timeframe trend, the right answer is to skip. Skipping is normal.
            Prices for stop and target are UNDERLYING prices (index or stock), not option premiums.
            Respond with one JSON object only, exactly in the requested schema.""";

    private WebClient openai, anthropic; // created on first use

    private synchronized WebClient client() {
        if (openai == null) openai = AiHttp.client("https://api.openai.com/v1");
        return openai;
    }

    private synchronized WebClient claude() {
        if (anthropic == null) anthropic = AiHttp.client("https://api.anthropic.com/v1");
        return anthropic;
    }
    private volatile String key, model;          // the provider in use
    private volatile String provider;              // LOCAL, HYBRID, CLAUDE or OPENAI; the dashboard switch changes it between your own agents and Claude
    private String openaiKey0 = "", anthropicKey0 = "", openaiModel0 = "", anthropicModel0 = "", started = "LOCAL";
    record Brain(String provider) { }
    static final String BRAIN_KEY = "ai-brain-v1";
    private final int ideaMinutes;
    private final ObjectMapper json;
    private final com.marketai.phase4.Journal journal;
    private volatile Mode mode;
    private final Deque<Decision> decisions = new ArrayDeque<>();
    private LocalDate callsDay = LocalDate.now(IST);
    private int callsToday, tokensToday;
    private volatile String lastError = "";
    private volatile int maxCallsPerDay = 400;
    private LocalDate capLoggedDay;

    /** ai.max-calls-per-day: AI requests allowed per trading day (0 = no limit). Background agents stop at 70%; the judge and the desk may use the rest. */
    @org.springframework.beans.factory.annotation.Value("${ai.max-calls-per-day:400}")
    public void setMaxCallsPerDay(int n) { maxCallsPerDay = Math.max(0, n); }

    public int maxCallsPerDay() { return maxCallsPerDay; }

    public synchronized int callsToday() { return callsDay.equals(LocalDate.now(IST)) ? callsToday : 0; }

    /** Pure: may another AI request go out? Trade-critical requests (judge, desk) may use the whole allowance, background ones only 70% of it. */
    public static boolean allowed(int used, int max, boolean critical) {
        if (max <= 0) return true;
        int limit = critical ? max : (int) Math.floor(max * 0.7);
        return used < limit;
    }

    private void capReached(boolean critical) {
        lastError = "Daily AI call limit reached (" + maxCallsPerDay + "). " + (critical ? "" : "Background agents stop at 70% so the judge and desk keep going. ") + "It resets tomorrow; change ai.max-calls-per-day to raise it.";
        boolean first;
        synchronized (this) { LocalDate d = LocalDate.now(IST); first = !d.equals(capLoggedDay); capLoggedDay = d; }
        if (first) log("LIMIT", "", "AI limit reached", lastError);
    }

    /** Test constructor: OpenAI only. */
    public AiTrader(String key, String model, int ideaMinutes, ObjectMapper json, com.marketai.phase4.Journal journal) {
        this("OPENAI", key, model, "", "claude-opus-5-6", ideaMinutes, json, journal);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public AiTrader(@Value("${ai.trader.provider:AUTO}") String provider,
                    @Value("${openai.api-key:}") String openaiKey, @Value("${openai.model:gpt-4.1-mini}") String openaiModel,
                    @Value("${anthropic.api-key:}") String anthropicKey, @Value("${anthropic.model:claude-opus-5-6}") String anthropicModel,
                    @Value("${ai.trader.idea-minutes:10}") int ideaMinutes, ObjectMapper json, com.marketai.phase4.Journal journal) {
        String ok = openaiKey == null ? "" : openaiKey.trim(), ak = anthropicKey == null ? "" : anthropicKey.trim();
        String p = provider == null ? "AUTO" : provider.trim().toUpperCase(Locale.ROOT);
        if (Set.of("AUTO","HYBRID").contains(p)) p = "LOCAL";
        if (!Set.of("LOCAL", "HYBRID", "CLAUDE", "OPENAI").contains(p)) throw new IllegalArgumentException("Unknown trader provider: " + p);
        this.openaiKey0 = ok; this.anthropicKey0 = ak; this.openaiModel0 = openaiModel; this.anthropicModel0 = anthropicModel; this.started = p;
        try { var b = journal == null ? null : journal.load(BRAIN_KEY, Brain.class).map(Brain::provider).orElse(null); if (b != null && Set.of("LOCAL", "HYBRID", "CLAUDE").contains(b)) p = b; } catch (RuntimeException ignored) { } // the switch on the dashboard wins over the setting
        if (!"CLAUDE".equals(p) && !"OPENAI".equals(p)) p = "LOCAL"; // old saved hybrid is migrated safely; an OpenAI setting keeps needing its key (no key = off)
        use(p);
        this.ideaMinutes = Math.max(5, ideaMinutes);
        this.json = json; this.journal = journal;
        Mode m = !configured() ? Mode.OFF : Mode.SHADOW;
        try { m = journal.load("ai-trader-v1", Saved.class).map(Saved::mode).orElse(m); } catch (RuntimeException ignored) { }
        if (m == Mode.LIVE) m = Mode.SHADOW; // never live straight after a restart: switch it on again deliberately
        this.mode = !configured() ? Mode.OFF : m;
    }

    /** Points everything that asks "own agents or Claude?" at one provider. */
    private void use(String p) {
        this.provider = p;
        this.key = hybrid() ? anthropicKey0 : local() ? "" : (p.equals("CLAUDE") || hybrid()) ? anthropicKey0 : openaiKey0;
        this.model = local() && !hybrid() ? LocalAgents.VERSION : (p.equals("CLAUDE") || hybrid()) ? anthropicModel0 : openaiModel0;
    }
    /** OWN = your own Java agents (paper only, free), CLAUDE = Claude decides. Commodity decisions have a separate provider. */
    public String brain() { return hybrid() ? "HYBRID" : local() ? "OWN" : "CLAUDE".equals(provider) ? "CLAUDE" : provider; }
    public Map<String,Object> providerStatus(){var m=new LinkedHashMap<String,Object>();m.put("brain",brain());m.put("generation",brainChanges);m.put("claudeReady",claudeReady());m.put("mode",mode().name());m.put("model",model);m.put("lastError",lastError);if(providerBudget!=null)m.put("usage",providerBudget.view());return m;}
    public boolean claudeReady() { return !anthropicKey0.isEmpty(); }
    private volatile long brainChanges;
    /** Goes up by one at every switch, so other parts can drop half-finished work of the other side. */
    public long brainChanges() { return brainChanges; }
    public synchronized void setBrain(String b) {
        String want = b == null ? "" : b.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("OWN","LOCAL","CLAUDE").contains(want)) throw new IllegalArgumentException("Choose OWN or CLAUDE");
        if ((want.equals("CLAUDE") || want.equals("HYBRID")) && anthropicKey0.isEmpty()) throw new IllegalStateException("Set ANTHROPIC_API_KEY in IntelliJ's environment variables and restart to use Claude");
        String p = want.equals("OWN") ? "LOCAL" : want; if (p.equals(provider)) return;
        String before = brain();
        // A provider change never arms orders. Persist before publishing.
        if (mode == Mode.LIVE) { persist("ai-trader-v1", new Saved(Mode.SHADOW)); mode = Mode.SHADOW; }
        persist(BRAIN_KEY, new Brain(p)); use(p); brainChanges++;
        log("MODE", "-", "Decisions by " + (local() ? "your own agents" : "Claude"), "Switched from " + before + " on the dashboard");
    }
    /** Claude's yes or no on a commodity setup that passed every rule and risk check. It cannot change the entry, stop, target or size. null = no answer. */
    public JsonNode commodityDecision(Object data) { return null; } // retired shared-provider route; commodity has its own provider service
    static final String COMMODITY_TASK = "You decide whether to take one paper trade on an MCX commodity future. The setup already passed every fixed rule and risk check; you only say TAKE or SKIP. "
        + "You cannot change the entry, stop, target or size, and the exit rules run without you. Judge the market data given: trend, market type, the 50 EMA, recent candles, buildup, costs and the day's results. "
        + "Answer only JSON: {\"decision\":\"TAKE\" or \"SKIP\",\"confidence\":0 to 1,\"reason\":\"one short plain sentence\"}.";

    /** Saves before the change is used, so a failed save stops the change. Without a journal (tests, no storage) nothing is saved. */
    private void persist(String id, Object v) { if (journal != null) journal.save(id, v); }

    public Mode mode() { return mode; }
    public int ideaMinutes() { return ideaMinutes; }
    public boolean hybrid() { return "HYBRID".equals(provider); }
    public boolean local() { return "LOCAL".equals(provider) || hybrid(); }
    public boolean configured() { return local() || !key.isEmpty(); }

    public synchronized void setMode(Mode m) {
        if (m == Mode.LIVE) throw new IllegalStateException("AI trader is paper-only; provider selection cannot authorize live trading");
        if (m != Mode.OFF && !configured()) throw new IllegalStateException("Set " + ((provider.equals("CLAUDE") || hybrid()) ? "ANTHROPIC_API_KEY" : "OPENAI_API_KEY") + " and restart to use the AI trader");
        if(mode!=m) {persist("ai-trader-v1", new Saved(m)); mode = m; brainChanges++;}
        log("MODE", "-", m.name(), "Changed from the dashboard");
    }

    // ------------------------------------------------------------------ readiness from the forward test
    @SuppressWarnings("unchecked")
    public List<Readiness> readiness(Map<String, Object> shadowStats) {
        var by = (Map<String, Map<String, Object>>) shadowStats.getOrDefault("byStrategy", Map.of());
        Readiness skipped = part(SKIPPED, by.get(SKIPPED), null);
        Readiness took = part(TOOK, by.get(TOOK), skipped);
        Readiness idea = part(IDEA, by.get(IDEA), null);
        Readiness big = part(BIG, by.get(BIG), null);
        return List.of(took, skipped, idea, big);
    }

    private static Readiness part(String name, Map<String, Object> g, Readiness compare) {
        int n = g == null ? 0 : ((Number) g.getOrDefault("count", 0)).intValue();
        double totalR = g == null ? 0 : ((Number) g.getOrDefault("totalR", 0.0)).doubleValue();
        double pnl = g == null ? 0 : ((Number) g.getOrDefault("netInr", g.getOrDefault("totalPnlInr", 0.0))).doubleValue(); // option money after charges, exits as live trading would make them
        int seen = g == null ? 0 : ((Number) g.getOrDefault("verified", n)).intValue(); // only trades with a verified exit price count as proof
        int wins = g == null ? 0 : ((Number) g.getOrDefault("wins", 0)).intValue();
        double avg = n == 0 ? 0 : totalR / n;
        if (name.equals(BIG)) return new Readiness(name, n, n == 0 ? 0 : 100.0 * wins / n, avg, pnl, false, "Paper only: ideas too big for your risk limit, followed as one lot");
        if (name.equals(SKIPPED)) return new Readiness(name, n, n == 0 ? 0 : 100.0 * wins / n, avg, pnl, false, "Comparison only: what the skipped signals did");
        String why; boolean ok;
        if (Math.min(n, seen) < MIN_SHADOW_TRADES) { ok = false; why = Math.min(n, seen) + " of " + MIN_SHADOW_TRADES + " shadow trades closed"; }
        else if (avg <= 0 || pnl <= 0) { ok = false; why = String.format(Locale.ROOT, "Not profitable in shadow (%.2fR per trade, INR %.0f)", avg, pnl); }
        else if (compare != null && compare.closed() >= 10 && avg <= compare.avgR()) { ok = false; why = String.format(Locale.ROOT, "Its picks (%.2fR) did not beat the signals it skipped (%.2fR)", avg, compare.avgR()); }
        else { ok = true; why = String.format(Locale.ROOT, "Proven in shadow: %d trades, %.2fR per trade, INR %.0f", n, avg, pnl); }
        return new Readiness(name, n, n == 0 ? 0 : 100.0 * wins / n, avg, pnl, ok, why);
    }

    /** ai.trader.require-proof (set true in application.yml): true = the judge and its ideas go live only after 20 profitable shadow trades. false = Live acts as soon as it is switched on. */
    @Value("${ai.trader.require-proof:true}")
    private volatile boolean requireProof;

    public boolean requireProof() { return requireProof; }

    /** True when the proof gate does not hold the AI judge back: either it is not required, or the judge's shadow record has earned it. */
    public boolean proofMet(Map<String, Object> shadowStats) { return !requireProof || readiness(shadowStats).get(0).ready(); }

    public boolean judgeLive(Map<String, Object> shadowStats) { return mode == Mode.LIVE && proofMet(shadowStats); }

    public boolean ideasLive(Map<String, Object> shadowStats) { return mode == Mode.LIVE && (!requireProof || readiness(shadowStats).get(2).ready()); }

    // ------------------------------------------------------------------ OpenAI calls
    /** null = no usable answer (treated as SKIP when trading live). */
    public Judgement judge(Map<String, Object> signal) {
        if (mode == Mode.OFF) return null;
        if(local()){double spot=LocalAgents.n(signal,"underlyingPrice"),stop=LocalAgents.n(signal,"stop"),target=LocalAgents.n(signal,"target"); String dir=String.valueOf(signal.get("direction")); boolean valid=dir.startsWith("CE")?stop<spot&&spot<target:dir.startsWith("PE")&&target<spot&&spot<stop; boolean take=valid&&Math.abs(target-spot)>=1.3*Math.abs(spot-stop);return new Judgement(take,take?0.7:0,0.5,null,null,"Local judge: directional geometry and reward/risk only",null,null); }
        String task = """
                A rule-based setup produced the trade below, and it passed a ~25-check pre-trade audit.
                Decide whether to TAKE it. Consider trend agreement, the audit warnings, time of day, how far price already moved,
                the history-test evidence, and yourRecentTrades (your own last results: learn from them). You may reduce size (sizeFraction 0.25-1.0) and you may TIGHTEN the stop or target
                (stop closer to entry, target closer to entry) but never widen them.
                nearbyLevels lists the closest support and resistance on the underlying; levelTargets is the rule-based Target 1 and Target 2.
                pauseStudy, when present, is your own research from the last trading pause (market view, focus, things to avoid): weigh it, but the rule and the audit decide.
                Also give target1 and target2: two profit levels (UNDERLYING prices) for the trader. Book part at target1, the rest at target2.
                target1 sits on the profit side of the entry and closer than target2, ideally just before the nearest strong level in the way;
                target2 is the final target and must not be further than the rule's target. Use null for both if you have no better levels than levelTargets.
                Schema: {"decision":"TAKE"|"SKIP","confidence":0..1,"sizeFraction":0.25..1,"stop":number|null,"target":number|null,"target1":number|null,"target2":number|null,"reason":"<=40 words"}""";
        JsonNode r = call(task, signal, 700, true, ClaudeApi.Job.JUDGE);
        if (r == null) return null;
        boolean take = "TAKE".equalsIgnoreCase(r.path("decision").asText(""));
        double conf = clamp(r.path("confidence").asDouble(0), 0, 1);
        double size = clamp(r.path("sizeFraction").asDouble(1), 0.25, 1);
        Double stop = r.path("stop").isNumber() ? r.path("stop").asDouble() : null;
        Double target = r.path("target").isNumber() ? r.path("target").asDouble() : null;
        Double t1 = r.path("target1").isNumber() ? r.path("target1").asDouble() : null;
        Double t2 = r.path("target2").isNumber() ? r.path("target2").asDouble() : null;
        return new Judgement(take, conf, size, stop, target, r.path("reason").asText("").trim(), t1, t2);
    }

    /** The AI's own trade ideas for the supplied snapshot (at most 2). */
    public List<Idea> propose(List<Map<String, Object>> snapshot) { return propose(snapshot, List.of()); }

    /** memory = the AI's own recent closed shadow/live trades, so it can learn from what worked. */
    public List<Idea> propose(List<Map<String, Object>> snapshot, List<Map<String, Object>> memory) { return propose(snapshot, memory, Map.of()); }

    /** budget = riskPerTradeInr and capitalInr right now, so the AI can prefer trades whose lot fits the risk limit. */
    public List<Idea> propose(List<Map<String, Object>> snapshot, List<Map<String, Object>> memory, Map<String, Object> budget) {
        if (mode == Mode.OFF || snapshot.isEmpty()) return List.of();
        String task = """
                Below is a snapshot of the watched underlyings (indices and F&O stocks): price, VWAP, yesterday's high/low/close,
                today's open/high/low, 5-minute EMA9/EMA20, normal 5-minute range (atr5) and the last 5-minute candles.
                yourRecentTrades shows how your earlier ideas ended; avoid repeating what lost.
                Propose AT MOST 2 intraday option trades with a clear edge, or none. For each: direction CE (expects up) or PE
                (expects down); stop and target as UNDERLYING prices; reward at least 1.5x the risk; risk between 0.3x and 3x atr5;
                timeStopMinutes 15-120.
                riskBudget.riskPerTradeInr is the most the trader may lose on one trade. Each underlying shows oneLotRiskInr (a rough loss for one lot
                with a stop of 1x atr5) and fitsBudget. Prefer underlyings where fitsBudget is true; an idea whose one lot is too big is only followed
                on paper and never traded. Never suggest a wider stop to make a lot fit.
                riskBudget.focus, when present, restricts which ideas are allowed: follow it exactly.
                Schema: {"ideas":[{"underlying":"<symbol as given>","direction":"CE"|"PE","stop":number,"target":number,"timeStopMinutes":int,"confidence":0..1,"reason":"<=40 words"}]}""";
        JsonNode r = call(task, Map.of("time", Instant.now().atZone(IST).toLocalTime().withNano(0).toString(), "underlyings", snapshot,
                "yourRecentTrades", memory, "riskBudget", budget), 1200, false, ClaudeApi.Job.JUDGE);
        if (r == null || !r.path("ideas").isArray()) return List.of();
        var out = new ArrayList<Idea>();
        for (JsonNode i : r.path("ideas")) {
            if (out.size() >= 2) break;
            out.add(new Idea(i.path("underlying").asText(""), i.path("direction").asText("").toUpperCase(Locale.ROOT),
                    i.path("stop").asDouble(Double.NaN), i.path("target").asDouble(Double.NaN), i.path("timeStopMinutes").asInt(60),
                    clamp(i.path("confidence").asDouble(0), 0, 1), i.path("reason").asText("").trim()));
        }
        return out;
    }

    /** One label from the context agent's answer, before validation. */
    public record Context(String underlying, String verdict, String lean, String reason) {}

    /**
     * Context agent: labels every underlying in the snapshot GO, CAUTION or SKIP and gives a direction lean.
     * extras = weekday, F&O ban list and nearby events. null = no usable answer; empty = nothing to label.
     */
    public List<Context> context(List<Map<String, Object>> snapshot, Map<String, Object> extras) {
        if (mode == Mode.OFF || snapshot.isEmpty()) return List.of();
        String task = """
                You are a filter that runs BEFORE the rule-based setups. Below are the watched underlyings (price, VWAP, gapPct,
                yesterday's levels, 5-minute EMA9/EMA20, normal 5-minute range atr5, last 5-minute candles) and today's context
                (weekday, F&O ban list, events within a day).
                For EACH underlying give: verdict GO (normal conditions for a breakout rule), CAUTION (something raises the risk:
                an event within a day, a big gap, a choppy range, late in the session) or SKIP (avoid today: in the ban list, a
                results or major event today, an extreme gap, no usable structure). Prefer CAUTION over SKIP unless the data clearly says avoid.
                lean: UP, DOWN or NEUTRAL = the direction the data favours (price against VWAP, EMA9 against EMA20, gap, yesterday's levels).
                You have NO news feed: never mention news you were not given.
                Schema: {"labels":[{"underlying":"<symbol as given>","verdict":"GO"|"CAUTION"|"SKIP","lean":"UP"|"DOWN"|"NEUTRAL","reason":"<=25 words"}]}""";
        var data = new LinkedHashMap<String, Object>(extras);
        data.put("underlyings", snapshot);
        JsonNode r = call(task, data, 400 + 90 * snapshot.size(), false, ClaudeApi.Job.QUICK);
        if (r == null || !r.path("labels").isArray()) return null;
        var out = new ArrayList<Context>();
        for (JsonNode l : r.path("labels")) {
            if (out.size() >= snapshot.size()) break;
            out.add(new Context(l.path("underlying").asText(""), l.path("verdict").asText("").toUpperCase(Locale.ROOT),
                    l.path("lean").asText("NEUTRAL").toUpperCase(Locale.ROOT), l.path("reason").asText("").trim()));
        }
        return out;
    }


    /** One stock-picker choice from the AI's answer, before validation. */
    public record Pick(String underlying, int rank, String lean, String reason) {}

    /**
     * Picker agent: ranks the best underlyings to focus on right now, for every kind of suggestion the app makes.
     * null = no usable answer; empty = nothing to rank.
     */
    public List<Pick> pick(List<Map<String, Object>> snapshot, Map<String, Object> extras, int n) {
        if (mode == Mode.OFF || snapshot.isEmpty()) return List.of();
        String task = """
                You are a stock picker for an intraday and scalping assistant. Below are the watched underlyings (price, VWAP, gapPct,
                yesterday's levels, 5-minute EMA9/EMA20, normal 5-minute range atr5, last 5-minute candles) and today's context
                (weekday, F&O ban list, events within a day).
                Choose up to %d underlyings that look best to focus on in the next hour: a clear direction, room to move compared
                with atr5, trading away from a choppy range, and no ban-list entry or event risk. Rank them, 1 = best.
                lean: UP or DOWN = the direction the data favours. Skip anything in the ban list. Choose fewer than %d, or none,
                when nothing looks clean. You have NO news feed: never mention news you were not given.
                Schema: {"picks":[{"underlying":"<symbol as given>","rank":1,"lean":"UP"|"DOWN","reason":"<=25 words"}]}""".formatted(n, n);
        var data = new LinkedHashMap<String, Object>(extras);
        data.put("underlyings", snapshot);
        JsonNode r = call(task, data, 400 + 70 * n, false, ClaudeApi.Job.QUICK);
        if (r == null || !r.path("picks").isArray()) return null;
        var out = new ArrayList<Pick>();
        for (JsonNode l : r.path("picks")) {
            if (out.size() >= n) break;
            out.add(new Pick(l.path("underlying").asText(""), l.path("rank").asInt(out.size() + 1),
                    l.path("lean").asText("").toUpperCase(Locale.ROOT), l.path("reason").asText("").trim()));
        }
        return out;
    }


    /** Post-mortem of a run of losing trades (written while the app is paused). */
    public record Cause(String id, String cause, boolean avoidable) {}

    public record Postmortem(String summary, List<Cause> trades, List<String> changes) {}

    /** Reads the AI's post-mortem answer: keeps only the trade ids that were asked about and at most three changes. */
    static Postmortem parsePostmortem(JsonNode r, Set<String> ids) {
        if (r == null || r.path("summary").asText("").isBlank()) return null;
        var causes = new ArrayList<Cause>();
        for (JsonNode t : r.path("trades")) {
            String id = t.path("id").asText("");
            if (!ids.contains(id) || t.path("cause").asText("").isBlank()) continue;
            causes.add(new Cause(id, t.path("cause").asText("").trim(), t.path("avoidable").asBoolean(false)));
        }
        var changes = new ArrayList<String>();
        for (JsonNode c : r.path("changes")) {
            if (changes.size() >= 3) break;
            String x = c.asText("").trim();
            if (!x.isEmpty()) changes.add(x);
        }
        return new Postmortem(r.path("summary").asText("").trim(), causes, changes);
    }

    /**
     * Asks the AI what went wrong in a run of losing trades. trades = one map per trade (plan, result, reasons, context,
     * the underlying's 5-minute candles around it). null = no usable answer.
     */
    public Postmortem postmortem(List<Map<String, Object>> trades) {
        if (trades.isEmpty()) return null;
        String task = """
                You review a run of consecutive losing trades from an intraday options and shares assistant. The assistant is now paused.
                For each trade you get its plan (entry, stop, target, exit, P&L, minutes held), the rule and the reasons it was suggested
                (audit, support and resistance, AI judge note), the context label and picker rank at that time, and the 5-minute candles of the
                underlying from before the entry to after the exit ([time, open, high, low, close]).
                Work out why each trade lost, using only this data. Separate bad luck (stopped by normal noise while the setup was sound) from
                avoidable mistakes (against the trend or VWAP, entry into resistance or support, chasing after the breakout, a stop too wide or too tight,
                late in the session, event risk, a wide spread). Say so when the data cannot tell. Then say what the trades have in common and give up to 3
                changes that could be checked against past data. Never suggest raising risk limits or removing a safety check.
                You have NO news feed: never mention news you were not given.
                Schema: {"summary":"<=60 words","trades":[{"id":"<trade id as given>","cause":"<=40 words","avoidable":true|false}],"changes":["<=30 words"]}""";
        var ids = new HashSet<String>();
        for (var t : trades) ids.add(String.valueOf(t.get("id")));
        JsonNode r = call(task, Map.of("trades", trades), 700 + 350 * trades.size(), false, ClaudeApi.Job.PLANNER);
        return parsePostmortem(r, ids);
    }


    // ------------------------------------------------------------------ AI pilot: the day's strategy and the end-of-day report
    /** Strategies the pilot may pick: tested rules only (auto), or the two untested but both-way/long rules. Never spreads or the old momentum rule. */
    public static final Set<String> PICKABLE = Set.of("auto", "index-calls", "orb", "scalp");

    public record StrategyPick(String mode, String reason) {}

    static StrategyPick parsePick(String mode, String reason) {
        String m = mode == null ? "" : mode.trim().toLowerCase(Locale.ROOT);
        if (!PICKABLE.contains(m)) return null;
        String why = reason == null ? "" : reason.trim();
        if (why.length() > 400) why = why.substring(0, 400);
        return new StrategyPick(m, why);
    }

    /** Morning choice of today's strategy. data = finder results, forward-test record, rule guard, weekday. null = no usable answer. */
    public StrategyPick pickStrategy(Map<String, Object> data) {
        if (mode == Mode.OFF) return null;
        String task = """
                You choose today's strategy for an intraday options and shares assistant that is trading on PAPER (no real money).
                Options: "auto" = only rules that passed the strategy finder's training, unseen-months and newest-month tests (safest, often few suggestions);
                "index-calls" = like auto but only NIFTY, BANKNIFTY and SENSEX calls from calls-only rules that passed the same tests (stocks keep auto rules); "orb" = opening-range breakout on every watched underlying, calls and puts, no finder test; "scalp" = 1-minute breakouts above VWAP, calls and shares only, no finder test.
                You get the finder's result per underlying, the paper record per strategy so far (byStrategy: trades, wins, totalR, rupees after charges),
                the rule guard (rules switched off) and today's weekday. Prefer "auto" when at least one underlying has an approved rule, unless the data gives a clear reason for another choice.
                Pick "orb" or "scalp" when "auto" has nothing approved or when a strategy has a better paper record over enough trades (at least 10). Say honestly when the data is thin.
                allowedStrategies lists the only modes you may choose today.
                You have NO news feed and cannot see today's prices: never claim to know today's market direction.
                Schema: {"mode":"auto"|"index-calls"|"orb"|"scalp","reason":"<=50 words"}""";
        JsonNode r = call(task, data, 500, false, ClaudeApi.Job.PLANNER);
        if (r == null) return null;
        return parsePick(r.path("mode").asText(""), r.path("reason").asText(""));
    }

    public record DayReport(String summary, List<String> wentWell, List<String> wentWrong, String tomorrow) {}

    static List<String> cleanList(JsonNode arr, int max) {
        var out = new ArrayList<String>();
        if (arr != null && arr.isArray())
            for (JsonNode n : arr) {
                String t = n.asText("").trim();
                if (t.isEmpty()) continue;
                out.add(t.length() > 220 ? t.substring(0, 220) : t);
                if (out.size() >= max) break;
            }
        return out;
    }

    static DayReport parseReport(JsonNode r) {
        if (r == null || r.path("summary").asText("").isBlank()) return null;
        String tomorrow = r.path("tomorrow").asText("").trim();
        return new DayReport(r.path("summary").asText("").trim(), cleanList(r.path("wentWell"), 3), cleanList(r.path("wentWrong"), 3),
                tomorrow.length() > 300 ? tomorrow.substring(0, 300) : tomorrow);
    }

    /** End-of-day report. data = today's closed paper trades, the AI's decisions, the day's P&L and loss limit. null = no usable answer. */
    public DayReport dayReport(Map<String, Object> data) {
        if (mode == Mode.OFF) return null;
        String task = """
                You write the end-of-day report for an intraday options and shares assistant that traded on PAPER today.
                You get today's trades (rule, underlying, direction, outcome, R, rupees after charges), what the AI judge took or skipped, the context labels,
                today's strategy and the day's loss limit. Report honestly: what the day was, what went well, what went wrong or was avoidable, and one short plan for tomorrow.
                Use only the data given; say when there were no trades or too few to conclude anything. One day is a small sample: never present luck as skill.
                Never suggest raising risk limits or removing a safety check. You have NO news feed.
                Schema: {"summary":"<=60 words","wentWell":["<=30 words"],"wentWrong":["<=30 words"],"tomorrow":"<=40 words"}""";
        var rep = parseReport(call(task, data, 1400, false, ClaudeApi.Job.PLANNER));
        if (rep == null && retryable(lastError)) rep = parseReport(call(task, data, 2400, false, ClaudeApi.Job.PLANNER)); // an answer that was cut short or not JSON: one more try with more room
        return rep;
    }

    /** True when the last failure was an unusable answer (no JSON, or an empty one) rather than a key, limit or network problem, so asking again can help. */
    static boolean retryable(String lastError) { return lastError == null || lastError.isBlank() || lastError.contains("JSON"); }

    /**
     * A rule the AI researcher proposes for an index. Only the numbers of two existing calls-only rule types can change ("bounce" after a fall, "range"
     * scalp at support); everything is clamped here, so nothing outside the allowed box ever reaches a backtest.
     */
    public record RuleProposal(String family, double target, int startMinute, int endMinute, int drop, int lookback, int touches, String why) {}

    /** Clamps a proposal into the allowed box. Returns null when the family is not allowed. */
    public static RuleProposal cleanProposal(String family, double target, int startMinute, int endMinute, int drop, int lookback, int touches, String why) {
        String f = family == null ? "" : family.trim().toLowerCase(Locale.ROOT);
        if (!f.equals("bounce") && !f.equals("range")) return null;
        double t = Math.round(clamp(target, 1.0, 3.0) * 2) / 2.0;                    // 1.0, 1.5 ... 3.0
        int start = (int) clamp(startMinute, 9 * 60 + 20, 13 * 60);
        int end = (int) clamp(endMinute, start + 60, 14 * 60 + 30);
        int d = (int) clamp(drop, 3, 12);
        int look = (int) Math.round(clamp(lookback, 15, 90) / 5.0) * 5;
        int k = (int) clamp(touches, 2, 4);
        String w = why == null ? "" : why.trim();
        return new RuleProposal(f, t, start, end, d, look, k, w.length() > 200 ? w.substring(0, 200) : w);
    }

    static List<RuleProposal> parseProposals(JsonNode r) {
        var out = new ArrayList<RuleProposal>();
        if (r == null || !r.path("proposals").isArray()) return out;
        for (JsonNode p : r.path("proposals")) {
            if (out.size() >= 10) break;
            var x = cleanProposal(p.path("family").asText(""), p.path("target").asDouble(1.5), p.path("startMinute").asInt(585),
                    p.path("endMinute").asInt(870), p.path("drop").asInt(6), p.path("lookback").asInt(30), p.path("touches").asInt(2), p.path("why").asText(""));
            if (x != null) out.add(x);
        }
        return out;
    }

    /** The rule researcher: ideas for new calls-only rules on one index, from how the existing rules did. null = no usable answer. */
    public List<RuleProposal> proposeRules(Map<String, Object> data) {
        if (mode == Mode.OFF) return null;
        String task = """
                You help find a profitable call-buying rule for ONE index (NIFTY, BANKNIFTY or SENSEX). You are given how existing rules did on the index's
                1-minute history after charges: for the best rules, training and unseen-months results, plus the rules already tried (do not repeat them).
                Propose up to 6 NEW variants. You may only choose between two rule types and change their numbers:
                - "bounce": buy a call when price turns back above VWAP after a fall of `drop` times the normal 1-minute range (drop 3-12).
                - "range": buy a call at support inside a sideways range of `lookback` minutes (15-90) that touched support `touches` times (2-4).
                Both need: target (reward as a multiple of the risk, 1.0-3.0), startMinute and endMinute (entry window as minutes after midnight IST,
                for example 585 = 09:45 and 870 = 14:30; the window must be at least 60 minutes).
                Think about what the data says: which times of day or conditions the existing rules lose in, and change the window or the numbers for that reason.
                Do not claim a rule will make money; they are only tested afterwards by the app on history it did not tune on. You have NO news feed.
                Never propose anything outside these two types or ranges.
                Schema: {"proposals":[{"family":"bounce"|"range","target":number,"startMinute":int,"endMinute":int,"drop":int,"lookback":int,"touches":int,"why":"<=30 words"}]}""";
        JsonNode r = call(task, data, 900, false, ClaudeApi.Job.PLANNER);
        if (r == null) return null;
        return parseProposals(r);
    }

    /** The pause-day study: what to focus on, what to avoid and how to test improvements. */
    public record Focus(String underlying, String side, String rule, String why) {}

    public record Avoid(String what, String why) {}

    public record Study(String marketView, List<Focus> focus, List<Avoid> avoid, List<String> ruleNotes, String nextSession, String caveats) {}

    static Study parseStudy(JsonNode r) {
        if (r == null || (r.path("marketView").asText("").isBlank() && r.path("nextSession").asText("").isBlank())) return null;
        var focus = new ArrayList<Focus>();
        for (JsonNode f : r.path("focus")) {
            if (focus.size() >= 5) break;
            String u = f.path("underlying").asText("").trim(), why = f.path("why").asText("").trim();
            if (u.isEmpty() || why.isEmpty()) continue;
            String side = f.path("side").asText("EITHER").toUpperCase(Locale.ROOT);
            focus.add(new Focus(u, side.equals("UP") || side.equals("DOWN") ? side : "EITHER", f.path("rule").asText("").trim(), why));
        }
        var avoid = new ArrayList<Avoid>();
        for (JsonNode a : r.path("avoid")) {
            if (avoid.size() >= 4) break;
            String w = a.path("what").asText("").trim();
            if (!w.isEmpty()) avoid.add(new Avoid(w, a.path("why").asText("").trim()));
        }
        var notes = new ArrayList<String>();
        for (JsonNode n : r.path("ruleNotes")) {
            if (notes.size() >= 4) break;
            String x = n.asText("").trim();
            if (!x.isEmpty()) notes.add(x);
        }
        return new Study(r.path("marketView").asText("").trim(), focus, avoid, notes, r.path("nextSession").asText("").trim(), r.path("caveats").asText("").trim());
    }

    /**
     * Research during a trading pause: market regime, where results come from, and a plan for the next session.
     * data = the post-mortem, recent trades, past results by bucket, rule status, daily-candle digests, events. null = no usable answer.
     */
    public Study study(Map<String, Object> data) {
        String task = """
                You are the research analyst of an intraday options and shares assistant that is paused for a day after a losing streak.
                Your job now: find how the assistant can become profitable, using ONLY the data below (no news feed, no outside facts).
                Data: postmortem of the losing trades; recentAppTrades; evidence = results of past rule signals grouped by rule, underlying, direction and
                hour (R = profit in units of the risk to the stop; avgR = average per signal); ruleStatus (the rule the strategy finder approved per underlying,
                and rules switched off); markets = a daily-candle digest per watched underlying (last close, 1 and 5 day change %, average daily range %, position
                in the 20-day range %, above or below its 20-day average, EMA 9/20/50 and dailyTrend, RSI 14, ATR 14 %, average gap %); indiaVix = level, change, percentile and
                regime (high VIX means wide swings and expensive options); projectRulesAndChecks = the rules and checks the assistant really has, name them in your answer;
                events and the F&O ban list; agentEvidence.
                Do: (1) describe the market regime in plain words (trending or choppy, who leads, how volatile, what India VIX says); (2) find where the evidence is positive and where
                losses cluster (time of day, direction, rule, underlying) and say how many signals each claim rests on: under 10 is weak evidence, say so;
                (3) choose up to 5 focus ideas (underlying, side UP, DOWN or EITHER, rule, why) for the next session; (4) list up to 4 things to avoid;
                (5) up to 4 rule notes: concrete changes that can be tested on past data by the strategy finder or by the shadow test (never raise risk limits or
                remove a safety check); (6) a short plan for the next session.
                Be honest: no strategy guarantees a profit. When the data is too thin, say so and recommend fewer, more selective trades.
                Schema: {"marketView":"<=80 words","focus":[{"underlying":"<symbol>","side":"UP"|"DOWN"|"EITHER","rule":"<rule or setup>","why":"<=30 words"}],
                "avoid":[{"what":"<=15 words","why":"<=25 words"}],"ruleNotes":["<=30 words"],"nextSession":"<=70 words","caveats":"<=40 words"}""";
        return parseStudy(call(task, data, 1500, false, ClaudeApi.Job.PLANNER));
    }

    /** The AI's latest decisions about one underlying, newest first (for the live chart). */
    public synchronized List<Decision> decisionsFor(String underlying, int max) {
        var out = new ArrayList<Decision>();
        if (underlying == null) return out;
        for (var d : decisions) {
            if (underlying.equalsIgnoreCase(d.underlying())) { out.add(d); if (out.size() >= max) break; }
        }
        return out;
    }

    public String lastError() { return lastError; }

    /** The second, faster model: for the scalper and the other jobs where waiting costs money (anthropic.fast-model). */
    @Value("${anthropic.fast-model:claude-sonnet-5-6}")
    private String fastModel = "claude-sonnet-5-6";
    @Value("${ai.scalper.effort:medium}")
    private String scalperEffort = "medium";
    private final Map<ClaudeApi.Job, ClaudeApi.Stat> stats = new EnumMap<>(ClaudeApi.Job.class);
    private LocalDate statsDay = LocalDate.now(IST);
    private boolean scalperHurry; // the scalper's answers were too slow today: less thinking for the rest of the day

    private String modelFor(ClaudeApi.Job job) { return job.fast && fastModel != null && !fastModel.isBlank() ? fastModel.trim() : model; }
    private synchronized String effortFor(ClaudeApi.Job job) { return job != ClaudeApi.Job.SCALPER ? job.effort : scalperHurry ? "low" : scalperEffort == null || scalperEffort.isBlank() ? job.effort : scalperEffort.trim().toLowerCase(Locale.ROOT); }

    private synchronized ClaudeApi.Stat stat(ClaudeApi.Job job) {
        LocalDate d = LocalDate.now(IST);
        if (!d.equals(statsDay)) { statsDay = d; stats.clear(); scalperHurry = false; }
        return stats.computeIfAbsent(job, x -> new ClaudeApi.Stat());
    }

    private synchronized void score(ClaudeApi.Job job, String usedModel, String effort, double seconds, boolean answered, boolean cut, String problem) {
        var st = stat(job); st.asked++; st.model = usedModel; st.effort = effort == null ? "" : effort; st.time(seconds);
        if (answered) { st.answered++; st.seconds += seconds; } else st.failed++;
        if (cut) st.cutOff++;
        if (problem != null) st.last = problem;
        if (cut) log("AI", "-", "Cut off", job.label + ": " + problem);
        if (job == ClaudeApi.Job.SCALPER && !scalperHurry && !"low".equals(effort) && st.slow(25)) {
            scalperHurry = true; st.recent.clear();
            log("AI", "-", "Too slow", "The scalper's answers took more than 25 seconds three times: it thinks less for the rest of the day, so its trades are not missed");
        }
    }

    /** How Claude answered today, per kind of work, for the dashboard. */
    public synchronized List<Map<String, Object>> health() {
        var out = new ArrayList<Map<String, Object>>();
        for (var job : ClaudeApi.Job.values()) {
            var st = stat(job); var m = new LinkedHashMap<String, Object>();
            m.put("job", job.label); m.put("model", (provider.equals("CLAUDE") || hybrid()) ? modelFor(job) : model); m.put("effort", (provider.equals("CLAUDE") || hybrid()) ? effortFor(job) : "");
            m.put("asked", st.asked); m.put("answered", st.answered); m.put("cutOff", st.cutOff); m.put("failed", st.failed);
            m.put("avgSeconds", st.answered == 0 ? null : Math.round(st.seconds / st.answered * 10) / 10.0); m.put("lastProblem", st.last);
            out.add(m);
        }
        return out;
    }

    private JsonNode call(String task, Object data, int answerTokens, boolean critical, ClaudeApi.Job job) {
        return null; // no paid research, judge, exit, connection-test or other auxiliary jobs
    }
    public JsonNode compareScalp(String task,Object data){return null;} // paid comparisons permanently disabled
    @org.springframework.beans.factory.annotation.Autowired(required=false) private ProviderBudget providerBudget;
    private JsonNode call(String task, Object data, int answerTokens, boolean critical, ClaudeApi.Job job, String opportunity) {
        final long generation; final String activeProvider, activeKey, usedModel, effort;
        synchronized(this){generation=brainChanges;activeProvider=provider;activeKey=key;usedModel=Set.of("CLAUDE","HYBRID").contains(activeProvider)?modelFor(job):model;effort=Set.of("CLAUDE","HYBRID").contains(activeProvider)?effortFor(job):null;}
        if (!"CLAUDE".equals(activeProvider) || activeKey.isEmpty() || job!=ClaudeApi.Job.SCALPER || !paperEntryAllowed() || opportunity==null || providerBudget==null) return null;
        if (!allowed(callsToday(), maxCallsPerDay, critical)) { capReached(critical); return null; }
        long started = System.nanoTime();
        boolean cut = false;
        try {
            String user = json.writeValueAsString(data);
            String system=RULES+"\n"+task, ask=user+"\n\nAnswer with the JSON object only.";
            Map<?,?> resp=claudeAnswer(usedModel,system,ask,answerTokens,effort,Math.min(30,job.seconds),activeKey,generation,opportunity);
            int tokens=tokensOf(resp);cut=ClaudeApi.cutOff(resp);
            if(ClaudeApi.refused(resp))throw new IllegalStateException("Claude declined to answer this request");
            String content=ClaudeApi.text(resp);
            if(cut&&jsonObject(content)==null)throw new IllegalStateException("no JSON: answer cut off");
            countCall(tokens);
            String j = jsonObject(content);
            if (j == null) throw new IllegalStateException("no JSON in the answer");
            JsonNode answer = json.readTree(j);
            if(generation!=brainChanges || !paperEntryAllowed()) return null;
            lastError = "";
            score(job, usedModel, effort, (System.nanoTime() - started) / 1e9, true, cut, cut ? "answer cut off; no paid retry" : null);
            return answer;
        } catch (Exception e) {
            String why = AiHttp.connectionDropped(e) ? "Connection to the AI provider was dropped (no automatic retry): check internet, VPN, proxy or antivirus"
                    : String.valueOf(e.getMessage()).contains("Did not observe") || String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT).contains("interrupted") ? "No answer in time" : String.valueOf(e.getMessage());
            lastError = why;
            score(job, usedModel, effort, (System.nanoTime() - started) / 1e9, false, cut, why);
            return null;
        }
    }

    private Map<?, ?> claudeAnswer(String usedModel, String system, String user, int answerTokens, String effort, int seconds,String activeKey,long generation,String opportunity) {
        if(generation!=brainChanges||!paperEntryAllowed()) throw new IllegalStateException("Provider changed or main paper entry disabled");
        var body = ClaudeApi.body(usedModel, system, user, answerTokens, effort);
        ProviderBudget.Ticket ticket=providerBudget.reserve("index",opportunity,usedModel);
        long start=System.nanoTime(),in=-1,out=-1;boolean ok=false;
        try {
            Map<?, ?> resp = claude().post().uri("/messages").header("x-api-key", activeKey).header("anthropic-version", "2023-06-01")
                        .bodyValue(body).retrieve().bodyToMono(Map.class).block(Duration.ofSeconds(seconds));
            if (resp == null) throw new IllegalStateException("empty response");
            if(resp.get("usage") instanceof Map<?,?> u){if(u.get("input_tokens") instanceof Number n)in=n.longValue();if(u.get("output_tokens") instanceof Number n)out=n.longValue();}
            ok=true;return resp;
        } finally {if(ticket!=null)providerBudget.finish(ticket,ok,in,out,(System.nanoTime()-start)/1000000);}
    }

    private static int tokensOf(Map<?, ?> resp) {
        int t = 0;
        if (resp.get("usage") instanceof Map<?, ?> u) {
            if (u.get("input_tokens") instanceof Number n) t += n.intValue();
            if (u.get("output_tokens") instanceof Number n) t += n.intValue();
        }
        return t;
    }

    private synchronized void countCall(int tokens) {
        LocalDate d = LocalDate.now(IST);
        if (!d.equals(callsDay)) { callsDay = d; callsToday = 0; tokensToday = 0; }
        callsToday++; tokensToday += tokens;
    }

    /** One tiny request to check the key, credits and model. Works any time, also when the market is closed. */
    public Map<String, Object> testConnection() {
        var m = new LinkedHashMap<String, Object>();
        m.put("provider", local() ? (hybrid()?"Hybrid (local paper decisions; optional paid comparison)":"Local Java (paper only)") : (provider.equals("CLAUDE") || hybrid()) ? "Claude (Anthropic)" : "OpenAI"); m.put("model", model);
        if (local()) { m.put("ok", true); m.put("message", "Local Java engine available; no API request"); return m; }
        if (key.isEmpty()) {
            m.put("ok", false);
            m.put("message", "No key: set " + ((provider.equals("CLAUDE") || hybrid()) ? "ANTHROPIC_API_KEY" : "OPENAI_API_KEY") + " in IntelliJ's environment variables and restart");
            return m;
        }
        m.put("ok", false); m.put("message", "Key configured; connectivity not tested. Paid connection tests are disabled; use main paper-entry request health."); return m;
    }


    private static String hint(String err) {
        String e = err == null ? "" : err;
        if (e.contains("401")) return e + " (the key is wrong or not an API key: create one with 'Somewhere else')";
        if (e.contains("402") || e.toLowerCase(Locale.ROOT).contains("credit") || e.toLowerCase(Locale.ROOT).contains("billing")) return e + " (no API credits: buy credits in the Console's Billing page)";
        if (e.contains("404")) return e + " (model name not found: check ANTHROPIC_MODEL / OPENAI_MODEL)";
        if (e.contains("429")) return e + " (rate limit or quota: wait a minute or check your plan)";
        return e.isBlank() ? "the answer could not be read" : e;
    }

    /** The outermost {...} in a model answer (Claude may wrap JSON in prose or a code fence). */
    public static String jsonObject(String text) {
        if (text == null) return null;
        int a = text.indexOf('{'), b = text.lastIndexOf('}');
        return a < 0 || b <= a ? null : text.substring(a, b + 1);
    }

    // ------------------------------------------------------------------ validation (pure, tested)
    /** Why an idea is unusable, or null when it is valid. spot = current underlying price. */
    public static String invalid(Idea i, double spot, double atr5) {
        if (!"CE".equals(i.direction()) && !"PE".equals(i.direction())) return "direction must be CE or PE";
        if (!(spot > 0) || !(atr5 > 0) || Double.isNaN(i.stop()) || Double.isNaN(i.target())) return "missing price data";
        boolean up = "CE".equals(i.direction());
        if (up ? !(i.stop() < spot && spot < i.target()) : !(i.target() < spot && spot < i.stop())) return "stop/target on the wrong side of the price";
        double risk = Math.abs(spot - i.stop()), reward = Math.abs(i.target() - spot);
        if (reward < 1.5 * risk) return String.format(Locale.ROOT, "reward only %.1fx the risk (need 1.5x)", reward / risk);
        if (risk < 0.3 * atr5 || risk > 3 * atr5) return String.format(Locale.ROOT, "risk %.1fx the normal 5-minute range (need 0.3-3x)", risk / atr5);
        if (i.timeStopMinutes() < 15 || i.timeStopMinutes() > 120) return "time limit must be 15-120 minutes";
        return null;
    }

    /** Stop/target after the AI's tightening: only accepted when it is closer to entry and keeps at least 50% of the risk and 1R of reward. */
    public static double[] tightened(boolean up, double entry, double stop, double target, Double aiStop, Double aiTarget) {
        double risk = Math.abs(entry - stop);
        double s = stop, t = target;
        if (aiStop != null && (up ? aiStop > stop && aiStop <= entry - 0.5 * risk : aiStop < stop && aiStop >= entry + 0.5 * risk)) s = aiStop;
        double newRisk = Math.abs(entry - s);
        if (aiTarget != null && (up ? aiTarget < target && aiTarget >= entry + newRisk : aiTarget > target && aiTarget <= entry - newRisk)) t = aiTarget;
        return new double[]{s, t};
    }

    /**
     * The AI's two targets when they are usable, else null (the rule-based ones are used). Long: entry < t1 < t2 <= ruleTarget,
     * t1 at least 0.3R from the entry and t2 at least 0.1R beyond t1. Short is the mirror image.
     */
    public static double[] validTargets(boolean up, double entry, double stop, double ruleTarget, Double t1, Double t2) {
        if (t1 == null || t2 == null || Double.isNaN(t1) || Double.isNaN(t2)) return null;
        double risk = Math.abs(entry - stop);
        if (!(risk > 0)) return null;
        double d1 = up ? t1 - entry : entry - t1, d2 = up ? t2 - entry : entry - t2, dr = up ? ruleTarget - entry : entry - ruleTarget;
        if (d1 < 0.3 * risk || d2 - d1 < 0.1 * risk || d2 > dr + 1e-9) return null;
        return new double[]{t1, t2};
    }

    private static double clamp(double v, double lo, double hi) { return Double.isNaN(v) ? lo : Math.max(lo, Math.min(hi, v)); }

    // ------------------------------------------------------------------ decision log
    public synchronized void log(String kind, String underlying, String outcome, String reason) {
        decisions.addFirst(new Decision(Instant.now(), kind, underlying, outcome, reason == null ? "" : reason, groupOf(underlying, focus)));
        while (decisions.size() > 100) decisions.removeLast();
    }

    public synchronized Map<String, Object> status(Map<String, Object> shadowStats) {
        var m = new LinkedHashMap<String, Object>();
        m.put("brain", brain()); m.put("claudeReady", claudeReady());
        m.put("mode", mode); m.put("local", local()); m.put("configured", configured()); m.put("model", model); m.put("provider", local() ? (hybrid()?"Hybrid (local paper decisions; optional paid comparison)":"Local Java (paper only)") : (provider.equals("CLAUDE") || hybrid()) ? "Claude (Anthropic)" : "OpenAI"); m.put("ideaMinutes", ideaMinutes);
        m.put("callsToday", callsDay.equals(LocalDate.now(IST)) ? callsToday : 0);
        m.put("tokensToday", callsDay.equals(LocalDate.now(IST)) ? tokensToday : 0);
        m.put("maxCallsPerDay", maxCallsPerDay); m.put("capReached", maxCallsPerDay > 0 && callsToday() >= maxCallsPerDay);
        m.put("lastError", lastError); m.put("minShadowTrades", MIN_SHADOW_TRADES);
        m.put("readiness", readiness(shadowStats)); m.put("decisions", List.copyOf(decisions));
        return m;
    }

    // ------------------------------------------------------------------ lessons (Chronicler)
    public record LessonNote(String id, String lesson) {}

    /** Pure: one short lesson per trade id that was asked about; anything else is dropped. */
    static List<LessonNote> parseLessons(JsonNode r, Set<String> ids) {
        var out = new ArrayList<LessonNote>();
        if (r == null || !r.path("lessons").isArray()) return out;
        for (JsonNode n : r.path("lessons")) {
            String id = n.path("id").asText("");
            String t = n.path("lesson").asText("").trim();
            if (!ids.contains(id) || t.isEmpty()) continue;
            out.add(new LessonNote(id, t.length() > 220 ? t.substring(0, 220) : t));
        }
        return out;
    }

    /** One short lesson for each closed trade: what the setup was, how it ended, and the one thing to repeat or avoid. */
    public List<LessonNote> reviewTrades(List<Map<String, Object>> trades) {
        if (mode == Mode.OFF || trades.isEmpty()) return List.of();
        var ids = new HashSet<String>();
        for (var t : trades) ids.add(String.valueOf(t.get("id")));
        String task = """
                You are the trade journal keeper. Each item is a CLOSED trade (paper or live; kind says which rule or AI decision it came from).
                For each, write ONE short lesson (at most 30 words): what the setup was, why it likely worked or failed, and what to repeat or avoid.
                Use only the facts given (underlying, direction, time of day, rule, result in R, how it closed, what started it, how far it went against the trade). Do not invent market news.
                r is the index move; rupeesAfterCharges is the money, and the money decides whether it was a good trade.
                If one trade says nothing, say so briefly ("one trade, no conclusion").
                Schema: {"lessons":[{"id":"<id as given>","lesson":"..."}]}""";
        return parseLessons(call(task, trades, 900, false, ClaudeApi.Job.WATCH), ids);
    }

    // ------------------------------------------------------------------ research desk (bull, bear, market, news, portfolio manager)
    /** One structured debate for a trade the judge wants to take. null = no usable answer (the trade is then judged without the desk). */
    public Desk desk(Map<String, Object> data) {
        if (mode == Mode.OFF) return null;
        String task = """
                You run a small research desk. Five people look at ONE proposed option trade, in this order, and each writes a short note.
                1 bull researcher: the best honest case FOR the trade. 2 bear researcher: the best honest case AGAINST it (what could go wrong, what the rule cannot see).
                3 market analyst: the broad market and the index trend from the numbers given (nearbyLevels, preTradeAudit, time of day, historyEvidence).
                4 news analyst: use ONLY the headlines given (headlines: about this index first, then general market news). If there are none, say news is unavailable: tone NEUTRAL, risk NONE.
                  Never invent news. risk MAJOR only for a clear event that can move the index sharply today (policy decision, results, war, big global shock).
                5 portfolio manager: weigh both sides, the market and the news, the journalLessons and the audit, then decide PROCEED, SHRINK or SKIP.
                  The manager can never increase size, move a stop or target, or remove any check. SHRINK gives sizeFraction 0.25-0.75.
                Use only the facts given. Be specific and short. If the evidence is thin, say so and prefer SHRINK or SKIP over PROCEED.
                Schema: {"bull":{"case":"<=40 words","strength":0..1},"bear":{"case":"<=40 words","strength":0..1},
                "market":{"view":"BULLISH"|"BEARISH"|"NEUTRAL"|"VOLATILE","note":"<=30 words"},
                "news":{"tone":"POSITIVE"|"NEGATIVE"|"NEUTRAL"|"MIXED","risk":"NONE"|"MINOR"|"MAJOR","note":"<=30 words"},
                "manager":{"decision":"PROCEED"|"SHRINK"|"SKIP","sizeFraction":0.25..1,"reason":"<=40 words"}}""";
        return Desk.parse(call(task, data, 1100, true, ClaudeApi.Job.JUDGE));
    }

    @org.springframework.beans.factory.annotation.Autowired(required=false) private com.marketai.paper.PaperController paperEntry;
    private boolean paperEntryAllowed(){return mode==Mode.SHADOW && paperEntry!=null && paperEntry.remotePaperAllowed() && com.marketai.audit.Candles.isSession(Instant.now());}
    JsonNode paperScalp(String task,Object data,String opportunity){return call(task,data,900,false,ClaudeApi.Job.SCALPER,opportunity);}

    /** One background AI call for the crew brain (Scout, Strategist, Hunter). null when the AI trader is off, has no key or hit its cap. */
    public JsonNode crewCall(String task, Object data, int answerTokens, ClaudeApi.Job job) {
        if (mode == Mode.OFF) return null;
        return call(task, data, answerTokens, false, job);
    }
}
