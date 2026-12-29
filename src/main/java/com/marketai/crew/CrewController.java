package com.marketai.crew;

import com.marketai.ai.AiTrader;
import com.marketai.broker.ExecutionLedger;
import com.marketai.paper.PaperController;
import com.marketai.phase4.Telegram;
import com.marketai.strategy.*;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

/** The crew dashboard's data: seven agents, the "Why this trade?" traces, the lessons notebook, how good the AI's take/skip calls are, and the kill button. */
@RestController
@RequestMapping("/api/v1/crew")
public class CrewController {
    private final CrewBoard board;
    private final Lessons lessons;
    private final PaperController paper;
    private final ExecutionLedger execution;
    private final AiPilot pilot;
    private final ExpiryLive expiryLive;
    private final AutoTrade auto;
    private final AiTrader ai;
    private final ShadowTracker shadow;
    private final RuleResearcher researcher;
    private final Telegram telegram;
    private final Executioner executioner;
    private final NewsFeed news;

    public CrewController(CrewBoard board, Lessons lessons, PaperController paper, ExecutionLedger execution, AiPilot pilot, ExpiryLive expiryLive,
                          AutoTrade auto, AiTrader ai, ShadowTracker shadow, RuleResearcher researcher, Telegram telegram, Executioner executioner, NewsFeed news) {
        this.executioner = executioner; this.news = news;
        this.board = board; this.lessons = lessons; this.paper = paper; this.execution = execution; this.pilot = pilot; this.expiryLive = expiryLive;
        this.auto = auto; this.ai = ai; this.shadow = shadow; this.researcher = researcher; this.telegram = telegram;
    }

    private static String today() { return LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).toString(); }

    @GetMapping
    public Map<String, Object> status() {
        var m = new LinkedHashMap<String, Object>();
        var day = paper.dayStop();
        boolean liveOn = paper.liveOrdersOn();
        var agents = new ArrayList<Map<String, Object>>();
        String[][] meta = {
                {"Scout", "Reads live data, events and the market mood", "find"},
                {"Strategist", "Chooses the index and the rule to use now", "find"},
                {"Hunter", "Finds the entry setup", "find"},
                {"Analyst", "AI: takes or skips each setup, may shrink it or tighten levels", "ai"},
                {"Guardian", "Risk, size, loss stop and veto. Fixed rules in code", "rules"},
                {"Executioner", "Entry, exit, orders and the kill button", "rules"},
                {"Chronicler", "Writes lessons, backtests, builds skip filters", "learn"},
                {"Bull researcher", "Makes the best case for the trade", "desk"},
                {"Bear researcher", "Makes the best case against it", "desk"},
                {"Market analyst", "Reads the index trend and the market mood", "desk"},
                {"News analyst", "Reads today's headlines for the index", "desk"},
                {"Portfolio manager", "Weighs it all: proceed, shrink or skip. Never raises size", "desk"}};
        for (var a : meta) {
            var o = new LinkedHashMap<String, Object>();
            o.put("name", a[0]); o.put("role", a[1]); o.put("kind", a[2]);
            var b = board.beatOf(a[0]);
            o.put("last", b == null ? "No activity since the app started." : b.text());
            o.put("ageSeconds", b == null ? null : Duration.between(b.at(), Instant.now()).toSeconds());
            agents.add(o);
        }
        // facts that are cheap and exact: filled from the services themselves
        for (var o : agents) {
            switch ((String) o.get("name")) {
                case "Analyst" -> o.put("fact", "AI trader: " + ai.mode() + (ai.configured() ? "" : " (no API key)") + (ai.maxCallsPerDay() > 0 ? "; " + ai.callsToday() + " of " + ai.maxCallsPerDay() + " AI calls today" : "; " + ai.callsToday() + " AI calls today"));
                case "Guardian" -> o.put("fact", Boolean.TRUE.equals(day.get("paused")) ? "PAUSED: " + day.get("reason") : "Clear. Loss used: " + day.get("usedPct") + "% of today's limit");
                case "Executioner" -> o.put("fact", "Live orders " + (liveOn ? "ON" : "off") + (paper.halted() ? "; agent halted" : "")
                        + "; expiry-day live " + (expiryLive.armed(today()) ? "armed" : "not armed") + "; AI pilot live " + (pilot.liveArmed(today()) ? "armed" : "not armed")
                        + "; auto-trading " + (auto.on() ? "on" : "off"));
                case "News analyst" -> o.put("fact", news.enabled() ? news.status().get("headlines") + " headlines loaded" : "News feeds switched off");
                case "Portfolio manager" -> o.put("fact", "Desk " + (ai.mode() == AiTrader.Mode.OFF ? "off (AI trader is Off)" : "on with the Analyst"));
                case "Chronicler" -> o.put("fact", lessons.count() + " lessons, " + lessons.allFilters().stream().filter(f -> "BLOCK".equals(f.level())).count() + " blocks");
                default -> { }
            }
        }
        m.put("agents", agents);
        m.put("news", news.status());
        m.put("traces", board.traces());
        m.put("lessons", lessons.recent(12));
        m.put("filters", lessons.allFilters());
        m.put("accuracy", accuracy());
        var ev = executioner.evidence();
        var tr = new LinkedHashMap<String, Object>();
        tr.put("enabled", executioner.enabled()); tr.put("tracked", ev.tracked()); tr.put("avgR", Math.round(ev.avgR() * 100) / 100.0);
        tr.put("avgRTrail", Math.round(ev.avgRTrail() * 100) / 100.0); tr.put("proven", !executioner.approvedFor().isEmpty()); tr.put("firstGate", ev.proven()); tr.put("approvedFor", executioner.approvedFor()); tr.put("needed", ExitPolicy.MIN_TRADES);
        m.put("trailing", tr);
        m.put("kill", Map.of("halted", paper.halted(), "liveOrdersOn", liveOn));
        try { m.put("researcher", researcher.status()); } catch (RuntimeException ignored) { }
        return m;
    }

    /** How the AI's take and skip calls turned out, from the forward test: took vs skipped, count and average R. */
    @SuppressWarnings("unchecked")
    private Map<String, Object> accuracy() {
        var out = new LinkedHashMap<String, Object>();
        try {
            var by = (Map<String, Map<String, Object>>) shadow.stats().get("byStrategy");
            for (var k : new String[]{AiTrader.TOOK, AiTrader.SKIPPED}) {
                var g = by.get(k);
                var o = new LinkedHashMap<String, Object>();
                int n = g == null ? 0 : (Integer) g.get("count");
                o.put("trades", n);
                o.put("winRatePct", n == 0 ? 0 : Math.round(100.0 * (Integer) g.get("wins") / n));
                o.put("avgR", n == 0 ? 0 : Math.round((Double) g.get("totalR") / n * 100) / 100.0);
                out.put(k, o);
            }
            var took = (Map<String, Object>) out.get(AiTrader.TOOK);
            var skipped = (Map<String, Object>) out.get(AiTrader.SKIPPED);
            int nt = (Integer) took.get("trades"), ns = (Integer) skipped.get("trades");
            out.put("verdict", nt + ns < 20 ? "Too early to judge: needs about 20 closed trades (" + (nt + ns) + " so far)."
                    : (Double) took.get("avgR") > (Double) skipped.get("avgR")
                    ? "The AI's choices are helping: trades it took did better than trades it skipped."
                    : "The AI's choices are not helping yet: skipped trades did as well or better than taken ones.");
        } catch (RuntimeException e) {
            out.put("verdict", "Not enough data yet.");
        }
        return out;
    }

    /**
     * Kill: no new orders (the agent halts and pending candidates expire), live orders off, every live arming and auto-trading off.
     * It does NOT close positions that are already open at the broker: do that in Upstox (their stop and target orders stay in place).
     */
    @PostMapping("/kill")
    public Map<String, Object> kill() {
        paper.kill();
        try { execution.setLive(false, false); } catch (RuntimeException ignored) { }
        pilot.disarmLive();
        expiryLive.disarm();
        try { auto.set(false, ""); } catch (RuntimeException ignored) { }
        board.beat("Executioner", "KILL pressed: no new orders, live orders off, all live arming off.");
        try { telegram.send("KILL SWITCH pressed: no new orders, live orders off, live arming and auto-trading off. Open positions are NOT closed by the app: manage them in Upstox."); } catch (RuntimeException ignored) { }
        return status();
    }
}
