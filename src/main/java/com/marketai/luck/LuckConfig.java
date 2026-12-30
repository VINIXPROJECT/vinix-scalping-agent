package com.marketai.luck;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.Locale;

/** Every number of the paper scalper "Luck" (section "luck" in application.yml). They are starting points to be judged on paper, not proven values. Nothing else in the app reads them. */
@Component
public class LuckConfig {
    public static final String VERSION = "luck-v1";
    public boolean enabled = true;
    /* the day, in minutes after midnight */
    public int from = 9 * 60 + 20, lastEntry = 15 * 60 + 10, closeBy = 15 * 60 + 25;
    public String blackouts = "";                    // "2027-02-05 09:55-10:30, 2027-04-08 09:55-10:30"
    /* how old a price may be */
    public int maxBookMs = 500, maxOptionMs = 1500, maxSpotMs = 3000, gapSeconds = 15, warmSeconds = 120;
    /* the signal: order book, order flow and traded volume of the future, and the index itself */
    public double minObi = 0.25, minOfi = 0, minCvdZ = 1.5; public int confirmMs = 500;
    /* what must be normal */
    public double maxFutureSpread = 0.5, maxOptionSpreadPct = 1.0, minPace = 0.3, maxPace = 6, minStraddleRisePct = 0.2, maxOiAgainstPct = 1.0;
    /* costs: the expected move must be this many times what the trade costs */
    // moveFactor: how far price usually ends from where it began, as a part of the normal height of that time. For a price that wanders by chance it is one half
    public double edge = 1.3, moveFactor = 0.5, slippageTicks = 1;
    /* the pretended order */
    public int latencyMs = 250, entryMs = 2500, reprices = 1; public double entryBps = 15, exitBps = 35;
    /* the way out */
    public double stopRanges = 0.8, targetR = 2, lockFromR = 1, lockShare = 0.5, exitObi = 0.30; public int holdSeconds = 120, stagnantSeconds = 45, stuckSeconds = 30;
    /* money */
    public double capital = 50_000, risk = 1_500, dailyLoss = 3_000; public int tradesPerIndex = 20, afterLossSeconds = 60, afterWinSeconds = 15, toxicTrades = 5, toxicMinutes = 15; public double toxicR = -0.5;
    /* orders per second: the exchange limit is 10; Luck keeps to 7 and always leaves room for exits */
    public int ordersPerSecond = 7, keptForExits = 3;
    /* when a result begins to say something */
    public int needTrades = 100, needDays = 10, needEach = 30;

    public LuckConfig() { }

    @Autowired
    public LuckConfig(Environment env) {
        enabled = Boolean.parseBoolean(text(env, "luck.enabled", "true")); blackouts = text(env, "luck.blackouts", blackouts);
        from = clock(text(env, "luck.from", ""), from); lastEntry = clock(text(env, "luck.last-entry", ""), lastEntry); closeBy = clock(text(env, "luck.close-by", ""), closeBy);
        maxBookMs = whole(env, "max-book-ms", maxBookMs, 100, 5000); maxOptionMs = whole(env, "max-option-ms", maxOptionMs, 200, 10_000); maxSpotMs = whole(env, "max-spot-ms", maxSpotMs, 200, 10_000); warmSeconds = whole(env, "warm-seconds", warmSeconds, 60, 300);
        minObi = num(env, "min-obi", minObi); minCvdZ = num(env, "min-cvd-z", minCvdZ); minOfi = num(env, "min-ofi", minOfi);
        maxFutureSpread = num(env, "max-future-spread", maxFutureSpread); maxOptionSpreadPct = num(env, "max-option-spread-pct", maxOptionSpreadPct); maxOiAgainstPct = num(env, "max-oi-against-pct", maxOiAgainstPct);
        edge = Math.max(1, num(env, "edge", edge)); stopRanges = Math.max(0.2, num(env, "stop-ranges", stopRanges)); targetR = Math.max(1, num(env, "target-r", targetR)); holdSeconds = whole(env, "hold-seconds", holdSeconds, 10, 900); stagnantSeconds = whole(env, "stagnant-seconds", stagnantSeconds, 5, 900);
        capital = num(env, "capital", capital); risk = num(env, "risk", risk); dailyLoss = num(env, "daily-loss", dailyLoss); tradesPerIndex = whole(env, "trades-per-index", tradesPerIndex, 1, 200);
    }
    private static String text(Environment e, String k, String d) { var v = e.getProperty(k); return v == null || v.isBlank() ? d : v.trim(); }
    /** A value that cannot be read keeps the default, so a typing mistake never stops the app. */
    private static double num(Environment e, String k, double d) { try { double v = Double.parseDouble(text(e, "luck." + k, "" + d)); return Double.isFinite(v) && v >= 0 ? v : d; } catch (NumberFormatException x) { return d; } }
    private static int whole(Environment e, String k, int d, int lo, int hi) { return (int) Math.max(lo, Math.min(hi, Math.round(num(e, k, d)))); }
    static int clock(String s, int d) { return s.matches("\\d{1,2}:\\d\\d") ? Integer.parseInt(s.substring(0, s.indexOf(':'))) * 60 + Integer.parseInt(s.substring(s.indexOf(':') + 1)) : d; }

    /** The blackout this moment lies in, or null. */
    public String blackout(java.time.Instant now) {
        var z = now.atZone(com.marketai.audit.Candles.IST); int m = z.getHour() * 60 + z.getMinute();
        for (var one : blackouts.split(",")) { var p = one.trim().split("[ T]+"); if (p.length != 2 || !p[0].equals(z.toLocalDate().toString())) continue; var t = p[1].split("-"); if (t.length == 2 && m >= clock(t[0], 9999) && m < clock(t[1], -1)) return p[1]; }
        return null;
    }
    static String hm(int minute) { return String.format(Locale.ROOT, "%d:%02d", minute / 60, minute % 60); }
}
