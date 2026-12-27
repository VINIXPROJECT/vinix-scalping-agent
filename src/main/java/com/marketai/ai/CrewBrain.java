package com.marketai.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.marketai.strategy.AgentScore;
import com.marketai.strategy.ShadowTracker;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/**
 * An AI brain for three crew agents. It can only narrow, never widen:
 * <ul>
 * <li>Scout: reads the watched underlyings and today's headlines and names the ones to watch out for (SCOUT).</li>
 * <li>Strategist: names the underlyings whose approved rule should sit out today because the day does not suit it (STRATEGIST).</li>
 * <li>Hunter: when several setups are ready at once, says which one to look at first (the others stay as fallbacks).</li>
 * </ul>
 * SHADOW (Paper mode): the Hunter's pick goes first, unless it has clearly cost money. A trade that Scout or Strategist want to skip is still taken and
 * marked; the skip is followed only once skipping has clearly saved money (see AgentScore). With real orders switched on, SHADOW changes nothing.
 * LIVE (the trading-mode switch sets it for Semi and Fully automatic): with ai.crew-brain.require-proof=true each agent waits for that same proof;
 * without it they act right away. Either way the paper copies keep being followed. Each agent can be switched off by itself. All calls go through the AI trader, so the provider (Claude), the model and the
 * daily call cap are the same as everywhere else.
 */
@Service
public class CrewBrain {
    public enum Mode { OFF, SHADOW, LIVE }

    public record Note(String symbol, String why) {}

    public record Brief(Instant at, String summary, List<Note> watchOut, List<Note> sitOut) {}

    public record Pick(String symbol, String reason, Instant at) {}

    public static final String SKIP_PREFIX = AiTrader.CREW_SKIP_PREFIX, PICK_PREFIX = AiTrader.CREW_PICK_PREFIX, PASSED_PREFIX = AiTrader.CREW_PASSED_PREFIX;
    public static final int MAX_NOTES = 6;
    static final Duration BRIEF_FRESH = Duration.ofMinutes(90), HUNT_COOLDOWN = Duration.ofMinutes(10);
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private final AiTrader ai;
    private volatile Mode mode;
    private final int minutes;
    private final boolean requireProof;
    private volatile Brief brief;
    private volatile Pick lastPick;
    private volatile String lastPickSet = "";
    private volatile Instant lastPickAt = Instant.EPOCH;
    private final Set<String> trackedToday = new HashSet<>();
    private LocalDate trackedDay = LocalDate.now(IST);

    @Autowired
    public CrewBrain(AiTrader ai, @Value("${ai.crew-brain.mode:SHADOW}") String mode, @Value("${ai.crew-brain.minutes:30}") int minutes,
                     @Value("${ai.crew-brain.require-proof:true}") boolean requireProof, com.marketai.phase4.Journal journal) {
        this(ai, parseMode(mode), minutes, requireProof);
        this.journal = journal;
        try { journal.load(OFF_KEY, Off.class).ifPresent(o -> { if (o.agents() != null) for (String a : o.agents()) if (AgentScore.AGENTS.contains(a)) off.add(a); }); } catch (RuntimeException ignored) { }
    }

    // ------------------------------------------------------------------ one switch per agent
    public record Off(List<String> agents) {}
    private static final String OFF_KEY = "crew-agents-off-v1";
    private com.marketai.phase4.Journal journal;
    private final Set<String> off = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public boolean on(String agent) { return !off.contains(agent); }

    /** Switches one agent on or off; it stays that way after a restart. */
    public synchronized void setOn(String agent, boolean on) {
        if (!AgentScore.AGENTS.contains(agent)) throw new IllegalArgumentException("Unknown agent");
        if (on) off.remove(agent); else off.add(agent);
        if (journal != null) try { journal.save(OFF_KEY, new Off(List.copyOf(off))); } catch (RuntimeException ignored) { }
    }

    /** Scout and Strategist share one question to Claude: it is asked while at least one of them is on. */
    public boolean briefWanted() { return active() && (on(AgentScore.SCOUT) || on(AgentScore.STRATEGIST)); }

    CrewBrain(AiTrader ai, Mode mode, int minutes) { this(ai, mode, minutes, false); }

    CrewBrain(AiTrader ai, Mode mode, int minutes, boolean requireProof) { this.ai = ai; this.mode = mode; this.minutes = Math.max(15, minutes); this.requireProof = requireProof; }

    static Mode parseMode(String s) {
        try { return Mode.valueOf(s == null ? "SHADOW" : s.trim().toUpperCase(Locale.ROOT)); } catch (IllegalArgumentException e) { return Mode.SHADOW; }
    }

    public Mode mode() { return mode; }
    /** Set by the trading-mode switch: off in Paper, on (LIVE, which still needs its proof) in Semi and Full. */
    public void setMode(Mode m) { mode = m == null ? Mode.OFF : m; }
    public int minutes() { return minutes; }
    /** True when the brain is on and the AI trader itself is not switched off. */
    public boolean active() { return mode != Mode.OFF && ai != null && ai.mode() != AiTrader.Mode.OFF; }

    // ------------------------------------------------------------------ Scout and Strategist: one morning brief, refreshed every ai.crew-brain.minutes
    /** Asks the AI for the brief. Call outside any lock: it waits for the network. */
    public Brief refreshBrief(List<Map<String, Object>> snapshot, Map<String, List<String>> headlines, Map<String, String> rules, Instant now) {
        if (!briefWanted() || snapshot == null || snapshot.isEmpty()) return brief;
        var known = new LinkedHashSet<String>();
        for (var m : snapshot) known.add(String.valueOf(m.get("symbol")));
        var data = new LinkedHashMap<String, Object>();
        data.put("watched", snapshot); data.put("headlines", headlines); data.put("approvedRuleToday", rules);
        String task = """
                You are two members of a small trading crew. The rules already found trades; you may only make the crew MORE careful, never less.
                Scout: from the candles and the headlines given, name up to 6 watched underlyings to WATCH OUT for today (a big gap, a headline event
                such as results or a policy decision, or an unusual move that the rules cannot see).
                Strategist: from approvedRuleToday and the day's picture (trend or chop, gap, volatility), name up to 6 underlyings whose approved rule should SIT OUT today
                because the day does not suit that rule.
                Use only the symbols and facts given. Never invent news. If nothing worries you, return empty lists: doing nothing is a fine answer.
                Schema: {"summary":"<=40 words","watchOut":[{"symbol":"<as given>","why":"<=20 words"}],"sitOut":[{"symbol":"<as given>","why":"<=20 words"}]}""";
        if(ai.local()){
            var watch=new ArrayList<Note>(); var sit=new ArrayList<Note>();
            for(var m:snapshot){String sym=String.valueOf(m.get("symbol")); double gap=LocalAgents.n(m,"gapPct"), atr=LocalAgents.n(m,"atr5"), e9=LocalAgents.n(m,"ema9_5m"), e20=LocalAgents.n(m,"ema20_5m");
                if(Math.abs(gap)>=1 && watch.size()<MAX_NOTES)watch.add(new Note(sym,"Local scout: large opening gap"));
                if(atr>0 && Math.abs(e9-e20)<0.2*atr && sit.size()<MAX_NOTES)sit.add(new Note(sym,"Local strategist: weak trend separation"));
            }
            brief=new Brief(now,"Local numerical scan; headlines not interpreted",List.copyOf(watch),List.copyOf(sit));return brief;
        }
        var parsed = parseBrief(ai.crewCall(task, data, 900, ClaudeApi.Job.JUDGE), known, now);
        if (parsed != null) brief = parsed;
        return brief;
    }

    /** Validates the AI's answer: only known symbols, at most MAX_NOTES each, short text. null when the answer is unusable. */
    static Brief parseBrief(JsonNode r, Set<String> known, Instant now) {
        if (r == null || !r.isObject()) return null;
        return new Brief(now, clip(r.path("summary").asText(""), 300), notes(r.path("watchOut"), known), notes(r.path("sitOut"), known));
    }

    private static List<Note> notes(JsonNode arr, Set<String> known) {
        var out = new ArrayList<Note>();
        var seen = new HashSet<String>();
        if (arr != null && arr.isArray())
            for (JsonNode n : arr) {
                String sym = n.path("symbol").asText("").trim();
                if (known.contains(sym) && seen.add(sym) && out.size() < MAX_NOTES) out.add(new Note(sym, clip(n.path("why").asText(""), 160)));
            }
        return List.copyOf(out);
    }

    /** Why the AI would skip this underlying today, or null. A skip only ever comes from a fresh brief. */
    public String skipReason(String symbol, Instant now) {
        var b = brief;
        if (!active() || b == null || symbol == null || Duration.between(b.at(), now).compareTo(BRIEF_FRESH) > 0) return null;
        if (on(AgentScore.SCOUT)) for (var n : b.watchOut()) if (n.symbol().equals(symbol)) return "Scout: " + n.why();
        if (on(AgentScore.STRATEGIST)) for (var n : b.sitOut()) if (n.symbol().equals(symbol)) return "Strategist: " + n.why();
        return null;
    }

    public Brief brief() { return brief; }

    // ------------------------------------------------------------------ Hunter: which ready setup to look at first
    /** One AI call for the current set of ready setups, at most one per ten minutes while the set stays the same. null = no opinion. */
    public Pick hunt(List<Map<String, Object>> candidates, Instant now) {
        if (!active() || !on(AgentScore.HUNTER) || candidates == null || candidates.size() < 2) return null;
        var syms = new TreeSet<String>();
        for (var c : candidates) syms.add(c.get("symbol") + "|" + c.get("direction"));
        String set = String.join(",", syms);
        if (set.equals(lastPickSet) && Duration.between(lastPickAt, now).compareTo(HUNT_COOLDOWN) < 0) return lastPick;
        lastPickSet = set; lastPickAt = now;
        var data = new LinkedHashMap<String, Object>();
        data.put("readySetups", candidates);
        String task = """
                You are the Hunter on a small trading crew. Several rule setups are ready at the same moment and the crew can only act on one at a time.
                All of them already passed the rules. Pick the ONE to look at first: the cleanest picture, the best room to the target, the least crowded with the others.
                You cannot add a trade, change a stop or a target, or make a trade bigger. Use only the facts given.
                Schema: {"pick":"<symbol as given>","reason":"<=30 words"}""";
        if(ai.local()){var best=candidates.stream().filter(c->Double.isFinite(LocalAgents.hunterScore(c))).max(Comparator.comparingDouble(LocalAgents::hunterScore));lastPick=best.map(c->new Pick(String.valueOf(c.get("symbol")),"Local hunter: premium reward/risk and signal strength",now)).orElse(null);return lastPick;}
        lastPick = parsePick(ai.crewCall(task, data, 400, ClaudeApi.Job.WATCH), candidates, now);
        return lastPick;
    }

    static Pick parsePick(JsonNode r, List<Map<String, Object>> candidates, Instant now) {
        if (r == null) return null;
        String sym = r.path("pick").asText("").trim();
        for (var c : candidates) if (String.valueOf(c.get("symbol")).equals(sym)) return new Pick(sym, clip(r.path("reason").asText(""), 200), now);
        return null;
    }

    public Pick lastPick() { return lastPick; }

    // ------------------------------------------------------------------ may the advice change a trade?
    /** Follow this skip ("Scout: ..." or "Strategist: ...")? paperOnly = no real order can go out. */
    public boolean followSkip(String why, List<ShadowTracker.Shadow> closed, boolean paperOnly) {
        if (why == null || !active() || ai.local()) return false;
        return skipActs(mode, requireProof, paperOnly, () -> AgentScore.of(why.startsWith("Scout") ? AgentScore.SCOUT : AgentScore.STRATEGIST, closed).state());
    }

    /** Look at the Hunter's pick first? */
    public boolean followPick(List<ShadowTracker.Shadow> closed, boolean paperOnly) {
        return active() && !ai.local() && pickActs(mode, requireProof, paperOnly, () -> AgentScore.of(AgentScore.HUNTER, closed).state());
    }

    /** A skip drops a trade, so it needs proof on paper too. */
    static boolean skipActs(Mode mode, boolean requireProof, boolean paperOnly, java.util.function.Supplier<AgentScore.State> score) {
        if (mode == Mode.LIVE && !requireProof) return true;
        return (mode == Mode.LIVE || mode == Mode.SHADOW && paperOnly) && score.get() == AgentScore.State.HELPS;
    }

    /** A pick only changes the order, so paper follows it from the start and stops when it has clearly cost money. Real orders wait for proof. */
    static boolean pickActs(Mode mode, boolean requireProof, boolean paperOnly, java.util.function.Supplier<AgentScore.State> score) {
        if (paperOnly && mode != Mode.OFF) return score.get() != AgentScore.State.COSTS;
        return mode == Mode.LIVE && (!requireProof || score.get() == AgentScore.State.HELPS);
    }

    /** One line per agent for the dashboard: its switch, its score and what happens with its advice now. */
    public List<Map<String, Object>> scores(List<ShadowTracker.Shadow> closed, boolean paperOnly) {
        var out = new ArrayList<Map<String, Object>>();
        for (var s : AgentScore.all(closed)) {
            var m = new LinkedHashMap<String, Object>();
            boolean follows = active() && on(s.agent()) && switch (s.agent()) {
                case AgentScore.HUNTER -> pickActs(mode, requireProof, paperOnly, s::state);
                case AgentScore.EXIT_WATCH -> mode == Mode.LIVE && !paperOnly;
                default -> skipActs(mode, requireProof, paperOnly, s::state);
            };
            m.put("agent", s.agent()); m.put("on", on(s.agent())); m.put("state", s.state().name()); m.put("why", s.why());
            m.put("trades", s.trades()); m.put("withoutInr", s.withoutInr()); m.put("withInr", s.withInr()); m.put("helpInr", s.helpInr());
            m.put("now", !on(s.agent()) ? "Switched off" : !active() ? "Off, because the AI is off" : follows ? "Followed" : AgentScore.EXIT_WATCH.equals(s.agent()) ? "Both results recorded" : "Marked, not followed");
            out.add(m);
        }
        return out;
    }

    /** True once per key per day, so a paper copy is made only once for one setup. */
    public synchronized boolean firstToday(String key) {
        LocalDate d = LocalDate.now(IST);
        if (!d.equals(trackedDay)) { trackedDay = d; trackedToday.clear(); }
        return trackedToday.add(key);
    }

    // ------------------------------------------------------------------ text for the Crew page
    public String scoutLine() {
        var b = brief;
        if (!active() || !on(AgentScore.SCOUT)) return "";
        if (b == null) return " AI Scout: no brief yet.";
        return b.watchOut().isEmpty() ? " AI Scout: nothing to watch out for." : " AI Scout: watch out for " + names(b.watchOut()) + ".";
    }

    public String strategistLine() {
        var b = brief;
        if (!active() || !on(AgentScore.STRATEGIST)) return "";
        if (b == null) return " AI Strategist: no brief yet.";
        return b.sitOut().isEmpty() ? " AI Strategist: every approved rule fits today." : " AI Strategist: sit out " + names(b.sitOut()) + ".";
    }

    public String hunterLine() {
        var p = lastPick;
        return !active() || !on(AgentScore.HUNTER) || p == null ? "" : " AI Hunter: look at " + p.symbol() + " first (" + p.reason() + ").";
    }

    private static String names(List<Note> l) {
        var s = new ArrayList<String>();
        for (var n : l) s.add(n.symbol());
        return String.join(", ", s);
    }

    public Map<String, Object> status(List<ShadowTracker.Shadow> closed, boolean paperOnly) {
        var m = new LinkedHashMap<String, Object>();
        m.put("mode", mode.name()); m.put("active", active()); m.put("requireProof", requireProof); m.put("needed", AgentScore.MIN);
        m.put("brief", brief); m.put("lastPick", lastPick); m.put("agents", scores(closed, paperOnly));
        return m;
    }

    private static String clip(String s, int n) {
        s = s == null ? "" : s.replace('\n', ' ').trim();
        return s.length() <= n ? s : s.substring(0, n - 1) + "…";
    }
}
