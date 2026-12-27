package com.marketai.strategy;

import com.marketai.ai.AiTrader;
import com.marketai.audit.Candles;
import com.marketai.paper.PaperController;
import com.marketai.phase4.Telegram;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

/**
 * The AI pilot's two daily jobs, both only while the pilot is active (switch on, live orders off, AI trader working):
 *  1. Morning (09:05-14:30, once a day): the AI picks the day's strategy from the finder results and the paper record, and it is applied.
 *  2. Evening (from 15:35, once a day): the AI writes the end-of-day report, sent on Telegram. If the AI cannot be reached, a plain facts report is sent instead.
 * The AI approving suggestions and its own ideas lives in the agent loop (AgentRunner). The pilot never changes limits or the audit.
 */
@Component
public class AiPilotRunner {
    private final AiPilot pilot;
    private final PaperController paper;
    private final AiTrader ai;
    private final StrategyService strategy;
    private final StrategyFinder finder;
    private final ShadowTracker shadow;
    private final RuleGuard guard;
    private final Telegram telegram;
    private Instant lastPickTry = Instant.EPOCH, lastReportTry = Instant.EPOCH;

    @Autowired
    public AiPilotRunner(AiPilot pilot, PaperController paper, AiTrader ai, StrategyService strategy, StrategyFinder finder,
                         ShadowTracker shadow, RuleGuard guard, Telegram telegram) {
        this.pilot = pilot; this.paper = paper; this.ai = ai; this.strategy = strategy; this.finder = finder;
        this.shadow = shadow; this.guard = guard; this.telegram = telegram;
    }

    static boolean weekday(Instant now) {
        DayOfWeek d = LocalDate.ofInstant(now, Candles.IST).getDayOfWeek();
        return d != DayOfWeek.SATURDAY && d != DayOfWeek.SUNDAY;
    }

    /** Morning window for the strategy pick. */
    static boolean pickWindow(int minuteOfDay) { return minuteOfDay >= 9 * 60 + 5 && minuteOfDay <= 14 * 60 + 30; }

    private int reportFails; // failed AI tries for today's report

    /** Pure: after the first failed AI try (with an error, before 20:00) the pilot waits once more; the second failure sends the plain numbers report. */
    static boolean retryReportLater(int failsSoFar, boolean hasError, boolean before20) { return hasError && before20 && failsSoFar < 1; }

    /** The report goes out from 15:35 until the evening. */
    static boolean reportWindow(int minuteOfDay) { return minuteOfDay >= 15 * 60 + 35 && minuteOfDay <= 21 * 60; }

    @Scheduled(scheduler="agents",initialDelay = 120_000, fixedDelay = 60_000)
    public void tick() {
        try {
            Instant now = Instant.now();
            String today = Candles.day(now).toString();
            if (!pilot.runs(paper.liveOrdersOn(), today) || ai.mode() == AiTrader.Mode.OFF || !weekday(now)) return;
            int mod = Candles.minuteOfDay(now);
            if (pickWindow(mod) && !pilot.pickedToday(today) && lastPickTry.plusSeconds(300).isBefore(now)) { lastPickTry = now; pickStrategy(today); }
            if (reportWindow(mod) && !pilot.reportedToday(today) && lastReportTry.plusSeconds(300).isBefore(now)) { lastReportTry = now; report(today, now); }
        } catch (RuntimeException ignored) { }
    }

    private void pickStrategy(String today) {
        var data = new LinkedHashMap<String, Object>();
        data.put("weekday", LocalDate.parse(today).getDayOfWeek().toString());
        data.put("currentStrategy", strategy.mode());
        data.put("focus", strategy.focus());
        var rows = new ArrayList<Map<String, Object>>();
        for (var o : finder.outcomes()) {
            var m = new LinkedHashMap<String, Object>();
            m.put("underlying", o.symbol());
            m.put("approvedRule", o.approvedLabel() == null ? "none" : o.approvedLabel());
            if (o.approvedTrain() != null) { m.put("trainTrades", o.approvedTrain().trades()); m.put("trainAvgR", round(o.approvedTrain().avgR())); }
            if (o.approvedUnseen() != null) { m.put("unseenTrades", o.approvedUnseen().trades()); m.put("unseenAvgR", round(o.approvedUnseen().avgR())); }
            rows.add(m);
        }
        data.put("finder", rows);
        Object by = shadow.stats().get("byStrategy");
        data.put("paperRecordByStrategy", by == null ? Map.of() : by);
        try { data.put("ruleGuard", guard.status()); } catch (RuntimeException ignored) { }
        var allowed = eligible(finder.approvedKeys().size(), by instanceof Map<?, ?> m ? m : Map.of());
        data.put("allowedStrategies", allowed);
        var pick = ai.pickStrategy(data);
        if (pick == null) return; // retried in 5 minutes
        if (!allowed.contains(pick.mode())) pick = new AiTrader.StrategyPick(allowed.get(0), "The AI chose " + pick.mode() + ", but its record does not allow it. " + pick.reason());
        String before = strategy.mode();
        try { if (!before.equals(pick.mode())) strategy.setMode(pick.mode()); } catch (RuntimeException e) { return; }
        pilot.recordPick(today, pick.mode(), pick.reason());
        telegram.send("AI PILOT: today's strategy is " + pick.mode().toUpperCase(Locale.ROOT) + (before.equals(pick.mode()) ? " (unchanged)" : " (was " + before + ")") + ". " + pick.reason() + " "+(paper.liveOrdersOn()?"Live orders are on and armed for today.":"Paper trades only."));
    }

    /**
     * The strategies the pilot may choose, worked out from the record and not by the AI. "auto" and "index-calls" only trade rules the finder approved.
     * "orb" and "scalp" have no such test, so each drops out once it has at least 10 verified paper trades that lost money after charges. Pure.
     */
    static List<String> eligible(int approvedRules, Map<?, ?> byStrategy) {
        var out = new ArrayList<String>(List.of("auto", "index-calls"));
        for (String mode : List.of("orb", "scalp")) {
            double net = 0; int n = 0;
            for (var e : byStrategy.entrySet()) {
                String name = String.valueOf(e.getKey());
                boolean mine = mode.equals("orb") ? name.equals("Opening-range breakout") || name.equals("Breakout option") : name.equals("Scalp call") || name.equals("Scalp shares");
                if (!mine || !(e.getValue() instanceof Map<?, ?> g)) continue;
                if (g.get("verified") instanceof Number v) n += v.intValue();
                if (g.get("netInr") instanceof Number v) net += v.doubleValue();
            }
            if (n < 10 || net > 0) out.add(mode);
        }
        return out;
    }

    private void report(String today, Instant now) {
        var rows = new ArrayList<Map<String, Object>>();
        int closed = 0, wins = 0; double totalR = 0, pnl = 0;
        var closedToday = new ArrayList<ShadowTracker.Shadow>();
        try {
            for (var s : shadow.startedOn(Candles.day(now))) { // the whole day, not only the latest 50
                if (s.created == null || !Candles.day(s.created).toString().equals(today)) continue;
                var m = new LinkedHashMap<String, Object>();
                m.put("kind", s.strategy); m.put("underlying", s.underlyingSymbol); m.put("direction", s.direction);
                m.put("status", s.status); m.put("outcome", s.outcome); m.put("r", round(s.r));
                if (s.pnlKnown) m.put("rupeesAfterCharges", Math.round(s.pnlInr));
                rows.add(m);
                if ("CLOSED".equals(s.status) && !"Not observed".equals(s.outcome)) {
                    closedToday.add(s);
                    closed++; if (s.r > 0) wins++; totalR += s.r; if (s.pnlKnown) pnl += s.pnlInr;
                }
            }
        } catch (RuntimeException ignored) { }
        String facts = String.format(Locale.ROOT, "Paper trades closed today: %d (%d won), total %.2fR, about INR %.0f after charges.", closed, wins, totalR, pnl);
        var data = new LinkedHashMap<String, Object>();
        data.put("date", today); data.put("strategyToday", strategy.mode()); data.put("focus", strategy.focus()); data.put("trades", rows);
        data.put("facts", facts); data.put("dayStop", paper.dayStop());
        var rep = ai.dayReport(data);
        var text = new StringBuilder("AI PILOT REPORT " + today + ": ");
        if (rep == null) {
            boolean hasError = ai.lastError() != null && !ai.lastError().isBlank();
            boolean before20 = now.isBefore(Candles.day(now).atTime(20, 0).atZone(Candles.IST).toInstant());
            boolean wait = retryReportLater(reportFails, hasError, before20);
            reportFails++;
            if (wait) return; // one more try in 5 minutes; after that the plain numbers report goes out
            text.append("(the AI could not write the report) ").append(facts);
        } else {
            text.append(rep.summary()).append(' ').append(facts);
            if (!rep.wentWell().isEmpty()) text.append(" Went well: ").append(String.join("; ", rep.wentWell())).append('.');
            if (!rep.wentWrong().isEmpty()) text.append(" Went wrong: ").append(String.join("; ", rep.wentWrong())).append('.');
            if (!rep.tomorrow().isBlank()) text.append(" Tomorrow: ").append(rep.tomorrow());
        }
        reportFails = 0;
        String lines = tradeLines(closedToday);
        if (!lines.isEmpty()) text.append("\n\nTrades:\n").append(lines);
        if (text.length() > 3800) text.setLength(3800);
        pilot.recordReport(today, text.toString());
        telegram.send(text.toString());
    }

    /** One line per closed trade: time in and out, option, rule, how it ended, R and rupees after charges; then a total per rule. At most 25 trades. */
    static String tradeLines(List<ShadowTracker.Shadow> trades) {
        if (trades.isEmpty()) return "";
        var sorted = new ArrayList<>(trades);
        sorted.sort(Comparator.comparing((ShadowTracker.Shadow t) -> t.created == null ? Instant.EPOCH : t.created));
        var sb = new StringBuilder();
        int n = 0;
        for (var t : sorted) {
            if (n++ >= 25) { sb.append("... and ").append(sorted.size() - 25).append(" more\n"); break; }
            sb.append(n).append(". ").append(clock(t.created)).append('-').append(clock(t.closed)).append(' ')
              .append(t.symbol == null || t.symbol.isBlank() ? t.underlyingSymbol : t.symbol)
              .append(" [").append(t.strategy).append("] ").append(t.outcome)
              .append(String.format(Locale.ROOT, " %+.2fR", t.r));
            if (t.pnlKnown) sb.append(String.format(Locale.ROOT, " INR %+.0f", t.pnlInr));
            if (t.entry > 0 && t.exitPremium > 0) sb.append(String.format(Locale.ROOT, " (in %.2f, out %.2f)", t.entry, t.exitPremium));
            sb.append('\n');
        }
        var byRule = new TreeMap<String, double[]>();
        for (var t : sorted) { var a = byRule.computeIfAbsent(t.strategy, k -> new double[3]); a[0]++; a[1] += t.r; if (t.pnlKnown) a[2] += t.pnlInr; }
        sb.append("By rule: ");
        var parts = new ArrayList<String>();
        for (var e : byRule.entrySet()) parts.add(String.format(Locale.ROOT, "%s %d trades %+.2fR INR %+.0f", e.getKey(), (int) e.getValue()[0], e.getValue()[1], e.getValue()[2]));
        sb.append(String.join("; ", parts)).append('.');
        return sb.toString();
    }

    private static String clock(Instant t) {
        if (t == null) return "--:--";
        var z = t.atZone(Candles.IST);
        return String.format(Locale.ROOT, "%02d:%02d", z.getHour(), z.getMinute());
    }

    private static double round(double v) { return Math.round(v * 100) / 100.0; }
}
