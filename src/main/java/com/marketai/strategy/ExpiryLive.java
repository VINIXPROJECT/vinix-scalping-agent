package com.marketai.strategy;

import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Real orders for the expiry-day cheap calls (premium cap, one lot). Armed for one day by typing LIVE; never saved, so a restart disarms it.
 * Needs live orders on and the day not paused. At most MAX_TRADES a day and no new trade after a loss. The pre-trade audit, the risk limit
 * and the daily loss stop still apply to every order. It does not need the AI judge's record: you chose to go live without it.
 */
@Service
public class ExpiryLive {
    public static final String WORD = "LIVE";
    public static final int MAX_TRADES = 2;
    private volatile String armedDay = "";
    private volatile String countDay = "";
    private volatile int count;

    public synchronized String arm(String confirm, String day, boolean liveOrdersOn, boolean paused) {
        if (!WORD.equals(confirm == null ? "" : confirm.trim())) return "Type " + WORD + " to arm expiry-day live orders for today.";
        if (!liveOrdersOn) return "Turn the live orders switch on first (Settings, Trading mode).";
        if (paused) return "Trading is paused today (loss stop or losing streak).";
        armedDay = day;
        return null;
    }

    public synchronized void disarm() { armedDay = ""; }

    public boolean armed(String day) { return day != null && day.equals(armedDay); }

    public synchronized int tradesToday(String day) { return day.equals(countDay) ? count : 0; }

    public synchronized void placed(String day) {
        if (!day.equals(countDay)) { countDay = day; count = 0; }
        count++;
    }

    /** Why a live expiry-day order may not go out now, or null when it may. */
    public String blocker(String day, boolean liveOrdersOn, boolean paused, boolean lostToday) {
        if (!armed(day)) return "not armed";
        if (!liveOrdersOn) return "live orders are off";
        if (paused) return "paused for today";
        if (lostToday) return "stopped after a loss today";
        if (tradesToday(day) >= MAX_TRADES) return MAX_TRADES + " trades done today";
        return null;
    }

    public Map<String, Object> status(String day, boolean liveOrdersOn) {
        var m = new LinkedHashMap<String, Object>();
        m.put("armedToday", armed(day));
        m.put("tradesToday", tradesToday(day));
        m.put("maxTrades", MAX_TRADES);
        m.put("liveOrdersOn", liveOrdersOn);
        return m;
    }

    /** True when a closed expiry-day live trade today lost money (R below zero): live trading stops for the day. */
    public static boolean lostToday(List<ShadowTracker.Shadow> recent, String dayPrefixLabel, java.time.LocalDate today) {
        for (var s : recent) {
            if (s.strategy == null || !s.strategy.startsWith(dayPrefixLabel) || !"CLOSED".equals(s.status) || s.created == null) continue;
            if (!java.time.LocalDate.ofInstant(s.created, com.marketai.audit.Candles.IST).equals(today)) continue;
            if (s.r < 0 || (s.pnlKnown && s.pnlInr < 0)) return true;
        }
        return false;
    }
}
