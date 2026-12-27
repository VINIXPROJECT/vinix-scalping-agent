package com.marketai.strategy;

import com.marketai.ai.AiTrader;
import com.marketai.ai.ContextAgent;
import com.marketai.ai.PickerAgent;
import com.marketai.audit.AuditData;
import com.marketai.audit.AuditReference;
import com.marketai.audit.EventCalendar;
import com.marketai.audit.Candles;
import com.marketai.paper.PaperController;
import com.marketai.phase4.Telegram;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

/**
 * Drives the losing-streak pause: every 15 seconds it checks the closed trades, starts a pause when the last N all lost,
 * tells you on Telegram, and, while the app is off, asks the AI for a post-mortem of those trades (retrying every 5 minutes).
 * The post-mortem needs an AI key; without one the pause still applies and the dashboard shows the plain facts.
 */
@Component
public class LossStreakWatcher {
    private final PaperController paper;
    private final LossStreak streak;
    private final Telegram telegram;
    private final AiTrader ai;
    private final AuditData data;
    private final ContextAgent context;
    private final PickerAgent picker;
    private final StrategyFinder finder;
    private final StrategyService strategy;
    private final ShadowTracker shadow;
    private final RuleGuard guard;
    private final AuditReference reference;
    @org.springframework.beans.factory.annotation.Value("${audit.vix-key:NSE_INDEX|India VIX}")
    private String vixKey = "NSE_INDEX|India VIX";
    private Instant lastTry = Instant.EPOCH;
    private Instant lastStudyTry = Instant.EPOCH;

    @Autowired
    public LossStreakWatcher(PaperController paper, LossStreak streak, Telegram telegram, AiTrader ai, AuditData data, ContextAgent context, PickerAgent picker,
                             StrategyFinder finder, StrategyService strategy, ShadowTracker shadow, RuleGuard guard, AuditReference reference) {
        this.finder = finder;
        this.strategy = strategy;
        this.shadow = shadow;
        this.guard = guard;
        this.reference = reference;
        this.paper = paper;
        this.streak = streak;
        this.telegram = telegram;
        this.ai = ai;
        this.data = data;
        this.context = context;
        this.picker = picker;
        paper.setPauseSource(streak::pauseReason);
    }

    /** Closed app trades as plain lines. */
    public List<LossStreak.Line> lines() {
        var out = new ArrayList<LossStreak.Line>();
        for (var t : paper.closedTrades()) {
            String reason = t.reason == null ? "" : t.reason.length() > 700 ? t.reason.substring(0, 700) + "..." : t.reason;
            out.add(new LossStreak.Line(t.id.toString(), t.contract == null ? t.instrument : t.contract.tradingSymbol(), t.underlyingSymbol, t.direction, t.setup,
                    t.entry, t.exit, t.stop, t.target, t.quantity, t.pnl, t.created, t.closed, reason, LossStreak.exitKind(t.entry, t.exit, t.stop, t.target)));
        }
        return out;
    }

    public Map<String, Object> status() {
        var m = streak.status(lines(), Instant.now());
        var rows = PauseStudy.evidence(shadow.closedRuleTrades());
        m.put("evidence", rows);
        m.put("evidenceHeadline", PauseStudy.headline(rows));
        return m;
    }

    @Scheduled(scheduler="agents",initialDelay = 20_000, fixedDelay = 15_000)
    public void watch() {
        try {
            Instant now = Instant.now();
            var ep = streak.evaluate(lines(), now);
            if (ep != null) {
                telegram.send(streak.trades() + " LOSSES IN A ROW (INR " + Math.round(ep.totalPnl()) + "). Trading is off until " + LossStreak.WHEN.format(ep.resumeAt())
                        + ". " + (ai.configured() ? "The AI is analysing what went wrong; the report will be on the dashboard (Safety tab)." : "No AI key is set, so no analysis will be written; the facts are on the dashboard."));
            }
            if (!ai.configured()) return;
            var need = streak.needsAnalysis();
            if (need != null && !lastTry.plusSeconds(300).isAfter(now)) {
                lastTry = now;
                analyse(need, now);
                return;
            }
            var due = streak.studyDue(now);
            if (due != null && !lastStudyTry.plusSeconds(300).isAfter(now)) {
                lastStudyTry = now;
                study(due, now);
            }
        } catch (RuntimeException ignored) { }
    }

    private void analyse(LossStreak.Episode ep, Instant now) {
        var rows = new ArrayList<Map<String, Object>>();
        for (var l : ep.trades()) rows.add(describe(l, now));
        var pm = ai.postmortem(rows); // AI call outside any lock
        if (pm == null) {
            streak.recordFailure(ep.triggeredAt(), "The AI gave no usable answer" + (ai.lastError().isEmpty() ? "" : ": " + ai.lastError()) + ". It tries again every 5 minutes.");
            return;
        }
        streak.recordAnalysis(ep.triggeredAt(), pm, now);
        ai.log("POSTMORTEM", "-", "Written", pm.summary());
        telegram.send("ANALYSIS READY for the " + streak.trades() + " losing trades: " + pm.summary() + (pm.changes().isEmpty() ? "" : " Suggested changes: " + String.join("; ", pm.changes())));
    }

    // ------------------------------------------------------------------ pause-day study
    private void study(LossStreak.Episode ep, Instant now) {
        var data = studyData(ep, now);
        var st = ai.study(data); // AI call outside any lock
        if (st == null) {
            streak.recordStudyFailure(ep.triggeredAt(), "The AI gave no usable answer" + (ai.lastError().isEmpty() ? "" : ": " + ai.lastError()) + ". It tries again every 5 minutes.");
            return;
        }
        boolean refresh = ep.study() != null;
        streak.recordStudy(ep.triggeredAt(), st, now);
        ai.log("STUDY", "-", refresh ? "Refreshed" : "Written", st.nextSession());
        var focus = new ArrayList<String>();
        for (var f : st.focus()) focus.add(f.underlying() + (f.side().equals("EITHER") ? "" : " " + f.side().toLowerCase(Locale.ROOT)));
        telegram.send((refresh ? "TRADING RESUMES at " + LossStreak.WHEN.format(ep.resumeAt()) + ". Updated plan: " : "STUDY READY for the next session: ") + st.nextSession()
                + (focus.isEmpty() ? "" : " Focus: " + String.join(", ", focus) + "."));
    }

    Map<String, Object> studyData(LossStreak.Episode ep, Instant now) {
        var d = new LinkedHashMap<String, Object>();
        d.put("today", Candles.day(now).getDayOfWeek() + " " + Candles.day(now));
        d.put("tradingResumes", LossStreak.WHEN.format(ep.resumeAt()));
        if (ep.analysis() != null) d.put("postmortem", Map.of("summary", ep.analysis().summary(), "changes", ep.analysis().changes()));
        else d.put("postmortem", "not written");
        var recent = new ArrayList<Map<String, Object>>();
        var all = lines();
        all.sort(Comparator.comparing(LossStreak.Line::closed).reversed());
        for (var l : all) {
            if (recent.size() >= 15) break;
            var m = new LinkedHashMap<String, Object>();
            m.put("instrument", l.symbol()); m.put("rule", l.setup()); m.put("direction", l.direction()); m.put("pnl", l.pnl()); m.put("exit", l.exitKind());
            m.put("closedAt", l.closed().atZone(Candles.IST).toLocalDateTime().toString());
            recent.add(m);
        }
        d.put("recentAppTrades", recent);
        var ruleTrades = shadow.closedRuleTrades();
        var ev = PauseStudy.evidence(ruleTrades);
        d.put("evidence", ev);
        d.put("evidenceSignals", ruleTrades.size());
        var rules = new ArrayList<Map<String, Object>>();
        try {
            for (var o : finder.outcomes()) {
                var m = new LinkedHashMap<String, Object>();
                m.put("symbol", o.symbol()); m.put("approvedRule", o.approvedLabel() == null ? "none" : o.approvedLabel());
                if (o.approvedId() == null && o.verdict() != null) m.put("whyNot", o.verdict().length() > 120 ? o.verdict().substring(0, 120) : o.verdict());
                rules.add(m);
            }
        } catch (RuntimeException ignored) { }
        d.put("ruleStatus", Map.of("finder", rules, "switchedOffOrWatched", guard.status()));
        var markets = new ArrayList<Map<String, Object>>();
        var symbols = new ArrayList<String>();
        try {
            for (String k : finder.universe()) {
                if (markets.size() >= 20) break;
                String sym = strategy.symbolOf(k);
                try {
                    var pack = data.get(k, true, 600);
                    var dg = pack == null ? null : PauseStudy.digest(sym, pack.daily());
                    if (dg != null) { markets.add(dg); symbols.add(sym); }
                } catch (RuntimeException ignored) { }
            }
        } catch (RuntimeException ignored) { }
        d.put("markets", markets);
        try {
            var vp = data.get(vixKey, true, 600);
            var vx = vp == null ? null : PauseStudy.vix(vp.daily());
            d.put("indiaVix", vx == null ? "not available" : vx);
        } catch (RuntimeException e) { d.put("indiaVix", "not available"); }
        d.put("projectRulesAndChecks", PauseStudy.TOOLBOX);
        try {
            var events = new ArrayList<Map<String, Object>>();
            var today = Candles.day(now);
            for (String sym : symbols) {
                boolean index = sym.toUpperCase(Locale.ROOT).startsWith("NIFTY") || sym.toUpperCase(Locale.ROOT).contains("BANK") || sym.toUpperCase(Locale.ROOT).startsWith("SENSEX");
                for (var e : EventCalendar.applicable(reference.events(), sym, index, today, 3)) {
                    var m = new LinkedHashMap<String, Object>();
                    m.put("symbol", sym); m.put("date", e.date().toString()); m.put("type", e.type()); m.put("severity", e.severity().name());
                    events.add(m);
                }
            }
            d.put("events", events);
            var banned = reference.banned();
            d.put("inBanList", banned == null ? "not available" : symbols.stream().filter(x -> banned.contains(x.toUpperCase(Locale.ROOT))).toList());
        } catch (RuntimeException ignored) { }
        var agents = new LinkedHashMap<String, Object>();
        try {
            agents.put("contextAgent", ((ContextAgent.Outcomes) context.status(ruleTrades).get("outcomes")).reading());
            agents.put("stockPicker", ((PickerAgent.Outcomes) picker.status(ruleTrades).get("outcomes")).reading());
        } catch (RuntimeException ignored) { }
        d.put("agentEvidence", agents);
        return d;
    }

    private Map<String, Object> describe(LossStreak.Line l, Instant now) {
        var m = new LinkedHashMap<String, Object>();
        m.put("id", l.id());
        m.put("instrument", l.symbol());
        m.put("underlying", l.underlying());
        m.put("direction", "CE".equals(l.direction()) ? "up (call or shares)" : "down (put)");
        m.put("rule", l.setup());
        m.put("entry", l.entry()); m.put("stop", l.stop()); m.put("target", l.target()); m.put("exit", l.exit()); m.put("exitedAt", l.exitKind());
        m.put("quantity", l.quantity()); m.put("pnl", l.pnl());
        m.put("suggestedAt", l.opened() == null ? null : l.opened().atZone(Candles.IST).toLocalDateTime().toString());
        m.put("closedAt", l.closed() == null ? null : l.closed().atZone(Candles.IST).toLocalDateTime().toString());
        m.put("whySuggested", l.reason());
        var key = keyOf(l);
        if (key != null && l.opened() != null) {
            try {
                var lab = context.labelAt(key, l.opened());
                if (lab != null) m.put("contextLabel", lab.verdict() + ", leaned " + lab.lean() + ": " + lab.reason());
                var pk = picker.pickFor(key, l.opened());
                if (pk != null) m.put("pickerRank", "#" + pk.rank() + " pick, leaned " + pk.lean());
            } catch (RuntimeException ignored) { }
            m.put("candles5m", candles(key, l, now));
        }
        return m;
    }

    private String keyOf(LossStreak.Line l) {
        for (var t : paper.closedTrades()) if (t.id.toString().equals(l.id())) return t.underlyingKey;
        return null;
    }

    /** The underlying's 5-minute candles from 30 minutes before the suggestion to 30 minutes after the close (at most 48). */
    private Object candles(String key, LossStreak.Line l, Instant now) {
        try {
            var pack = data.get(key, false, 60);
            if (pack == null || l.opened() == null || l.closed() == null) return "not available";
            Instant from = l.opened().minus(Duration.ofMinutes(30)), to = l.closed().plus(Duration.ofMinutes(30));
            var out = new ArrayList<List<Object>>();
            for (var b : Candles.aggregate(pack.minutes(), 5, now.plus(Duration.ofDays(1)))) {
                if (b.time().isBefore(from) || b.time().isAfter(to)) continue;
                out.add(List.of(b.time().atZone(Candles.IST).toLocalTime().toString(), r2(b.open()), r2(b.high()), r2(b.low()), r2(b.close())));
                if (out.size() >= 48) break;
            }
            return out.isEmpty() ? "not available" : out;
        } catch (RuntimeException e) { return "not available"; }
    }

    private static double r2(double v) { return Math.round(v * 100) / 100.0; }
}
