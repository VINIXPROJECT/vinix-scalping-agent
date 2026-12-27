package com.marketai.strategy;

import com.marketai.phase4.Journal;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI pilot: the AI agent runs the day on PAPER. While it is active:
 *  - the AI judge decides every audited suggestion (TAKE or SKIP) and its own trade ideas are followed, all as paper trades;
 *  - each morning the AI picks the day's strategy (auto, orb or scalp);
 *  - after the close it sends an end-of-day report on Telegram.
 * It never raises risk limits or skips the pre-trade audit. With live orders on it goes quiet (suggestions wait for you) unless live trading was
 * ARMED for today by typing LIVE, which also needs every live gate met; the AI judge then places real orders only through its own proven-record gate.
 * Turning it on needs the typed word PILOT. The setting is remembered after a restart, because it can only act on paper.
 */
@Service
public class AiPilot {
    public static final String WORD = "PILOT", LIVE_WORD = "LIVE";
    private static final String KEY = "ai-pilot-v1";

    /** What is saved: the switch and the once-a-day records. */
    public record Saved(boolean on, String pickDay, String pickMode, String pickReason, String reportDay, String reportText) {}

    private final Journal journal;
    private volatile boolean on;
    private volatile Instant changedAt;
    private volatile String pickDay = "", pickMode = "", pickReason = "", reportDay = "", reportText = "";
    /** The day live trading is armed for. Never saved: a restart disarms it, like the auto-trading switch. */
    private volatile String armedDay = "";

    public AiPilot(Journal journal) {
        this.journal = journal;
        try {
            if (journal != null) journal.load(KEY, Saved.class).ifPresent(s -> {
                on = s.on(); pickDay = nz(s.pickDay()); pickMode = nz(s.pickMode()); pickReason = nz(s.pickReason());
                reportDay = nz(s.reportDay()); reportText = nz(s.reportText());
            });
        } catch (RuntimeException ignored) { }
    }

    private static String nz(String s) { return s == null ? "" : s; }

    public boolean on() { return on; }

    /** True only when the switch is on AND live orders are off: the pilot never acts with real orders on. */
    public boolean active(boolean liveOrdersOn) { return on && !liveOrdersOn; }

    /** Turning on needs the typed word and a working AI trader (Shadow or Live); turning off never needs anything. Returns an error text, or null when done. */
    public synchronized String set(boolean wanted, String confirm, boolean aiReady) {
        if (wanted) {
            if (!WORD.equals(confirm == null ? "" : confirm.trim())) return "Type " + WORD + " to turn on the AI pilot.";
            if (!aiReady) return "Turn the AI trader on first (Shadow is enough) and make sure its API key works. The pilot needs it.";
        }
        on = wanted;
        changedAt = Instant.now();
        save();
        try { if (journal != null) journal.event(wanted ? "AI_PILOT_ON" : "AI_PILOT_OFF", Map.of("at", changedAt.toString(), "by", "dashboard")); } catch (RuntimeException ignored) { }
        return null;
    }

    /**
     * Arms the pilot for REAL orders for one day. Needs the typed word, the pilot on, and every live gate met (missing = the unmet gates, worded for the user).
     * The AI judge only places real orders once its own proven-record gate is met; arming never relaxes that gate. Returns an error text, or null when armed.
     */
    public synchronized String armLive(String confirm, String day, List<String> missing) {
        if (!LIVE_WORD.equals(confirm == null ? "" : confirm.trim())) return "Type " + LIVE_WORD + " to arm live trading for today.";
        if (!on) return "Turn the AI pilot on first.";
        if (missing != null && !missing.isEmpty()) return "Not ready for live trading: " + String.join("; ", missing) + ".";
        armedDay = day;
        try { if (journal != null) journal.event("AI_PILOT_LIVE_ARMED", Map.of("day", day, "by", "dashboard")); } catch (RuntimeException ignored) { }
        return null;
    }

    public synchronized void disarmLive() { armedDay = ""; }

    public boolean liveArmed(String day) { return day != null && day.equals(armedDay); }

    /** With the pilot on and live orders on, nothing is approved by the AI unless live was armed today: suggestions wait for you. */
    public boolean holdsLive(boolean liveOrdersOn, String day) { return on && liveOrdersOn && !liveArmed(day); }

    /** Whether the pilot's daily jobs (strategy pick, report) run: on paper always, with live orders only when armed today. */
    public boolean runs(boolean liveOrdersOn, String day) { return on && (!liveOrdersOn || liveArmed(day)); }

    public synchronized boolean pickedToday(String day) { return day.equals(pickDay); }

    public synchronized void recordPick(String day, String mode, String reason) {
        pickDay = day; pickMode = nz(mode); pickReason = nz(reason);
        save();
    }

    public synchronized boolean reportedToday(String day) { return day.equals(reportDay); }

    public synchronized void recordReport(String day, String text) {
        reportDay = day; reportText = nz(text);
        save();
    }

    private void save() {
        try { if (journal != null) journal.save(KEY, new Saved(on, pickDay, pickMode, pickReason, reportDay, reportText)); } catch (RuntimeException ignored) { }
    }

    public synchronized Map<String, Object> status(boolean liveOrdersOn, String today) {
        var m = new LinkedHashMap<String, Object>();
        m.put("on", on);
        m.put("active", active(liveOrdersOn));
        m.put("liveBlocks", on && liveOrdersOn && !liveArmed(today));
        m.put("armedToday", liveArmed(today));
        m.put("changedAt", changedAt == null ? null : changedAt.toString());
        m.put("todayMode", today.equals(pickDay) ? pickMode : "");
        m.put("todayWhy", today.equals(pickDay) ? pickReason : "");
        m.put("reportedToday", today.equals(reportDay));
        m.put("lastReport", reportText);
        m.put("lastReportDay", reportDay);
        return m;
    }
}
