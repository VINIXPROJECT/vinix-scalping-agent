package com.marketai.strategy;

import com.marketai.phase4.Journal;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Auto-trading switch: when on, a suggestion from the strategy finder's approved rule is approved by the agent itself,
 * instead of waiting for a click. It goes through the very same approve step as a click, so the pre-trade audit, risk limits,
 * daily loss stop, losing-streak pause and the live-orders switch all still apply. Off after every restart.
 */
@Service
public class AutoTrade {
    public static final String WORD = "AUTO";
    private final Journal journal;
    private volatile boolean on;
    private volatile Instant changedAt;
    private volatile int placedToday;
    private volatile String lastDay = "";
    private volatile String lastNote = "";

    public AutoTrade(Journal journal) { this.journal = journal; }

    public boolean on() { return on; }

    /** Turning on needs the typed word; turning off never does. Returns an error text, or null when done. */
    public synchronized String set(boolean wanted, String confirm) {
        if (wanted && !WORD.equals(confirm == null ? "" : confirm.trim())) return "Type " + WORD + " to turn on auto-trading.";
        on = wanted;
        changedAt = Instant.now();
        try { journal.event(wanted ? "AUTO_TRADE_ON" : "AUTO_TRADE_OFF", Map.of("at", changedAt.toString(), "by", "dashboard")); } catch (RuntimeException ignored) { }
        return null;
    }

    /** Called after each order the agent placed by itself. */
    public synchronized void placed(String what, String day) {
        if (!day.equals(lastDay)) { lastDay = day; placedToday = 0; }
        placedToday++;
        lastNote = what;
    }

    public synchronized Map<String, Object> status(String today) {
        var m = new LinkedHashMap<String, Object>();
        m.put("on", on);
        m.put("changedAt", changedAt == null ? null : changedAt.toString());
        m.put("placedToday", today.equals(lastDay) ? placedToday : 0);
        m.put("last", lastNote);
        return m;
    }
}
