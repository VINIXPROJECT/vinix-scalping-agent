package com.marketai.crew;

import com.marketai.ai.ScalpAi;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * What the app's own agents (fixed rules in Java, no AI call) are doing right now, for the Crew page. The normal scalper is shown as six agents in a row: every look at an index walks along
 * them until one of them stops it. It is told what happened and keeps it in memory for one day. It is a view: nothing reads it to decide a trade.
 */
public final class OwnTeam {
    public static final String DATA = "Data watcher", MARKET = "Market reader", SETUP = "Setup finder", OPTION = "Option picker", ENTRY = "Entry checker", TRADER = "Paper trader";
    public static final List<String> LANE = List.of(DATA, MARKET, SETUP, OPTION, ENTRY, TRADER);
    static final int TRIPS = 40, FRESH = 90;

    /** verdict: OK, WAIT or BLOCK. */
    public record Step(String agent, String verdict, String text) {}
    /** One look at one index. The same answer again is not a new line: times counts it. result: BOUGHT, WAITING or STOPPED; agent = where it ended. */
    public record Trip(String id, Instant first, Instant at, String symbol, String market, String result, String agent, String text, int times, List<Step> steps) {}
    private record Said(Instant at, String verdict, String text) {}
    private record Row(Instant at, String state, String agent, String text, String market) {}

    private final Map<String, Map<String, Said>> said = new HashMap<>(); // agent -> index -> what it last said
    private final Map<String, Row> rows = new LinkedHashMap<>();
    private final Map<String, Instant> seen = new HashMap<>();
    private final Deque<Trip> trips = new ArrayDeque<>();
    private final Map<String, Integer> stops = new LinkedHashMap<>();
    private int looks, bought, waits, number; private java.time.LocalDate day; private Instant since; // since: the first look after the start of the app, or of the day

    private void roll(Instant now) {
        var d = com.marketai.audit.Candles.day(now); if (d.equals(day)) return;
        day = d; said.clear(); rows.clear(); seen.clear(); trips.clear(); stops.clear(); looks = bought = waits = 0; since = null;
    }
    private void say(String agent, String sym, String verdict, String text, Instant now) { said.computeIfAbsent(agent, k -> new LinkedHashMap<>()).put(sym, new Said(now, verdict, clip(text))); }

    /** An agent beside the row did its round. */
    public synchronized void round(String agent, Instant now) { roll(now); seen.put(agent, now); }
    public synchronized Instant lastRound(String agent, Instant now) { roll(now); return seen.get(agent); }

    /** The prices of this index could not be used, so nobody could look at it. */
    public synchronized void blocked(String sym, String why, Instant now) {
        roll(now); say(DATA, sym, "BLOCK", why, now); rows.put(sym, new Row(now, "NO_DATA", DATA, clip(why), null));
    }
    /** The picture of this index is complete. */
    public synchronized void ready(String sym, Map<String, Object> d, Instant now) {
        roll(now); var r = rows.get(sym);
        if (r != null && "NO_DATA".equals(r.state()) && r.text().equals(textOf(DATA, sym)) && ODD.contains(sym) && Duration.between(r.at(), now).toSeconds() < 70) return; // this candle was refused as odd: that stands until the next one
        ODD.remove(sym); say(DATA, sym, "OK", "Index, candles and option prices are fresh", now); say(MARKET, sym, "OK", market(d), now);
        if (r == null || "NO_DATA".equals(r.state())) rows.put(sym, new Row(now, "READY", MARKET, "Prices are back. The next finished candle is looked at", market(d)));
    }
    private final Set<String> ODD = new HashSet<>();
    /** The prices are there but look wrong, so this candle is left alone. */
    public synchronized void odd(String sym, String why, Instant now) { blocked(sym, why, now); ODD.add(sym); }
    private String textOf(String agent, String sym) { var s = said.getOrDefault(agent, Map.of()).get(sym); return s == null ? "" : s.text(); }

    /** No look now, for a reason that has nothing to do with the market. */
    public synchronized void busy(String sym, String why, Instant now) { roll(now); var r = rows.get(sym); rows.put(sym, new Row(now, "BUSY", null, why, r == null ? null : r.market())); }

    /**
     * One finished look. agent = who stopped it after the rules had said yes (ENTRY), or null: then the decision itself says where it ended.
     * option is the name of the chosen option, when there is one.
     */
    public synchronized Trip look(String sym, Map<String, Object> d, ScalpAi.Decision dec, String agent, String why, String option, Instant now) {
        roll(now);
        String m = market(d), reason = plain(dec.reason()); var steps = new ArrayList<Step>();
        steps.add(new Step(DATA, "OK", "Index, candles and option prices are fresh"));
        String at, result = "STOPPED", text;
        if (dec.take()) {
            steps.add(new Step(MARKET, "OK", m)); steps.add(new Step(SETUP, "OK", reason)); steps.add(new Step(OPTION, "OK", option == null ? "Found an option that confirms it" : "Chose " + option));
            if (agent != null) { at = agent; text = why; steps.add(new Step(agent, "BLOCK", why)); }
            else { at = TRADER; result = "BOUGHT"; text = "Bought " + (option == null ? dec.put() ? "a put" : "a call" : option) + " on paper"; steps.add(new Step(ENTRY, "OK", "Price, gap, charges, size and safety checks passed")); steps.add(new Step(TRADER, "OK", text)); }
        } else if (dec.waiting()) {
            at = SETUP; text = why != null ? why : reason; if (why == null) result = "WAITING"; steps.add(new Step(MARKET, "OK", m)); steps.add(new Step(SETUP, why == null ? "WAIT" : "BLOCK", text));
        } else if ("PREMIUM_NOT_CONFIRMING".equals(dec.skipCode())) {
            int cut = reason.lastIndexOf(", but "); at = OPTION; text = cut < 0 ? reason : upper(reason.substring(cut + 6)); steps.add(new Step(MARKET, "OK", m)); steps.add(new Step(SETUP, "OK", cut < 0 ? "Found a setup" : reason.substring(0, cut))); steps.add(new Step(OPTION, "BLOCK", text));
        } else if (reason.toLowerCase(Locale.ROOT).startsWith("the market is barely moving") || reason.toLowerCase(Locale.ROOT).startsWith("no setup is allowed")) {
            at = MARKET; text = reason; steps.add(new Step(MARKET, "BLOCK", reason));
        } else { at = SETUP; text = reason; steps.add(new Step(MARKET, "OK", m)); steps.add(new Step(SETUP, "BLOCK", reason)); }
        if (looks++ == 0) since = now; if ("BOUGHT".equals(result)) bought++; else if ("WAITING".equals(result)) waits++; else stops.merge(at, 1, Integer::sum);
        for (var s : steps) say(s.agent(), sym, s.verdict(), s.text(), now);
        rows.put(sym, new Row(now, result, at, clip(text), m));
        var clipped = steps.stream().map(s -> new Step(s.agent(), s.verdict(), clip(s.text()))).toList();
        var same = trips.stream().filter(t -> t.symbol().equals(sym)).findFirst().orElse(null); Trip t;
        if (same != null && same.agent().equals(at) && same.result().equals(result) && !"BOUGHT".equals(result) && same.text().equals(clip(text))) { trips.remove(same); t = new Trip(same.id(), same.first(), now, sym, m, result, at, clip(text), same.times() + 1, clipped); }
        else t = new Trip("t" + ++number, now, now, sym, m, result, at, clip(text), 1, clipped);
        trips.addFirst(t); while (trips.size() > TRIPS) trips.removeLast();
        return t;
    }

    /** The six agents of the row. idle = why the whole team rests, or null. */
    public synchronized List<Map<String, Object>> lane(String idle, Instant now) {
        roll(now); var out = new ArrayList<Map<String, Object>>();
        for (var a : LANE) {
            var mine = said.getOrDefault(a, Map.of()); var lines = new ArrayList<Map<String, Object>>(); Said last = null; String sym = null;
            for (var e : mine.entrySet()) { lines.add(line(e.getKey(), e.getValue().verdict(), e.getValue().text(), e.getValue().at())); if (last == null || !e.getValue().at().isBefore(last.at())) { last = e.getValue(); sym = e.getKey(); } }
            boolean fresh = last != null && Duration.between(last.at(), now).toSeconds() <= FRESH;
            out.add(agent(a, JOB.get(a), KIND.get(a), idle != null ? "RESTING" : fresh ? "WORKING" : "WAITING", idle != null ? idle : fresh ? sym + ": " + last.text() : NOTHING.get(a), lines, last == null ? null : last.at(), stops.getOrDefault(a, 0), now));
        }
        return out;
    }
    public static Map<String, Object> line(String symbol, String verdict, String text, Instant at) { var m = new LinkedHashMap<String, Object>(); m.put("symbol", symbol); m.put("verdict", verdict); m.put("text", text); m.put("at", at == null ? null : at.toString()); return m; }
    /** state: WORKING, WAITING, RESTING or PROBLEM. */
    public static Map<String, Object> agent(String name, String job, String kind, String state, String text, List<Map<String, Object>> lines, Instant at, int stopped, Instant now) {
        var m = new LinkedHashMap<String, Object>(); m.put("name", name); m.put("job", job); m.put("kind", kind); m.put("state", state); m.put("text", text); m.put("lines", lines); m.put("ageSeconds", at == null ? null : Math.max(0, Duration.between(at, now).toSeconds())); m.put("stopped", stopped); return m;
    }
    public synchronized List<Map<String, Object>> indices(Instant now) {
        roll(now); var out = new ArrayList<Map<String, Object>>();
        rows.forEach((s, r) -> { var m = new LinkedHashMap<String, Object>(); m.put("symbol", s); m.put("state", r.state()); m.put("agent", r.agent()); m.put("text", r.text()); m.put("market", r.market()); m.put("at", r.at().toString()); out.add(m); });
        return out;
    }
    public synchronized List<Trip> trips(Instant now) { roll(now); return List.copyOf(trips); }
    public synchronized Map<String, Object> today(Instant now) { roll(now); var m = new LinkedHashMap<String, Object>(); m.put("looks", looks); m.put("bought", bought); m.put("waits", waits); m.put("stops", new LinkedHashMap<>(stops)); m.put("since", since == null ? null : since.toString()); return m; }
    /** The normal scalper's paper trades of today, oldest first, from the saved record. */
    static List<com.marketai.strategy.ShadowTracker.Shadow> purchases(List<com.marketai.strategy.ShadowTracker.Shadow> all, Instant now) {
        var d = com.marketai.audit.Candles.day(now); return all.stream().filter(s -> s.strategy != null && s.strategy.startsWith(com.marketai.ai.AiTrader.SCALP) && s.created != null && com.marketai.audit.Candles.day(s.created).equals(d)).sorted(Comparator.comparing(s -> s.created)).toList();
    }
    /** One purchase in plain words: when, what, how it ended and what it made after charges (null while it is open or when no checked price was seen). */
    static Map<String, Object> trade(com.marketai.strategy.ShadowTracker.Shadow s) {
        var p = String.valueOf(s.symbol).split(" "); boolean sold = s.asTradedOutcome != null || "CLOSED".equals(s.status); String end = s.asTradedOutcome != null ? s.asTradedOutcome : s.outcome;
        var m = new LinkedHashMap<String, Object>(); m.put("at", s.created.toString()); m.put("name", p.length > 2 ? p[0] + " " + p[1].replaceAll("\\.0$", "") + ("PE".equals(p[2]) ? " put" : "CE".equals(p[2]) ? " call" : " " + p[2]) : s.symbol); m.put("open", !sold);
        m.put("ended", !sold || end == null ? null : end.toLowerCase(Locale.ROOT).contains("target") ? "Target reached" : end.toLowerCase(Locale.ROOT).contains("time") ? "Time limit" : end.equals("Day end") ? "End of the day" : end.toLowerCase(Locale.ROOT).contains("stop") ? "Stop hit" : end); m.put("net", sold ? com.marketai.strategy.ShadowTracker.netInr(s) : null); return m;
    }
    /** Looks are counted in memory and start again with the app, purchases are not: they come from the saved trades, so a restart cannot make it look as if nothing had been bought. lane: the row of agents, corrected too. */
    public Map<String, Object> today(Instant now, List<com.marketai.strategy.ShadowTracker.Shadow> all, List<Map<String, Object>> lane) {
        var m = today(now); var l = purchases(all, now); if (l.isEmpty()) return m; m.put("bought", l.size()); m.put("trades", l.stream().map(OwnTeam::trade).toList());
        var at = l.get(l.size() - 1).created.atZone(com.marketai.audit.Candles.IST); for (var a : lane) if (TRADER.equals(a.get("name")) && String.valueOf(a.get("text")).startsWith("Nothing to buy")) a.put("text", String.format(Locale.ROOT, "Bought %d today, the last one at %02d:%02d. Waiting for the next trade that passes all checks", l.size(), at.getHour(), at.getMinute()));
        return m;
    }

    static final Map<String, String> JOB = Map.of(DATA, "Checks that index, candle and option prices are live and look normal", MARKET, "Names the kind of market. It decides which trades are allowed at all", SETUP, "Looks for a breakout, pullback, retest, range or failed-break trade", OPTION, "Finds an option whose own price confirms the trade", ENTRY, "Checks price, gap, charges, size and safety once more, and takes the best index", TRADER, "Buys on paper. It has no way to a real order while your own agents run");
    static final Map<String, String> KIND = Map.of(DATA, "find", MARKET, "find", SETUP, "find", OPTION, "rules", ENTRY, "rules", TRADER, "rules");
    static final Map<String, String> NOTHING = Map.of(DATA, "Waits for the first prices", MARKET, "Waits for a full set of prices", SETUP, "Waits for the next finished candle", OPTION, "Nothing to check: no setup has reached it", ENTRY, "Nothing to check: no option has reached it", TRADER, "Nothing to buy: no trade has passed all checks");

    /** The kind of market in plain words. */
    static String market(Map<String, Object> d) {
        String r = switch (String.valueOf(d.get("regime"))) { case "TREND_UP" -> "Rising market"; case "TREND_DOWN" -> "Falling market"; case "SIDEWAYS" -> "Sideways market"; case "BREAKOUT_TRANSITION" -> "Market starting to move"; case "HIGH_VOLATILITY" -> "Very fast market"; case "LOW_VOLATILITY" -> "Very quiet market"; case "MIXED" -> "No clear direction"; default -> "Kind of market not known"; };
        String t = switch (String.valueOf(d.get("trend5m"))) { case "UP" -> ", 5-minute trend up"; case "DOWN" -> ", 5-minute trend down"; default -> ""; };
        return r + t;
    }
    static String plain(String s) { return s == null || s.isBlank() ? "No reason given" : upper(s.replaceFirst("^LOCAL:? *", "").replaceFirst(" *\\(rule score (\\d+) of 100, not a chance of winning\\)", " (rule score $1 of 100)")); }
    private static String upper(String s) { return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1); }
    private static String clip(String s) { return s == null ? "" : CrewBoard.clip(s, 260); }
}
