package com.marketai.crew;

import com.marketai.audit.Candles;
import com.marketai.strategy.ShadowTracker;

import java.time.*;
import java.util.*;
import java.util.function.Function;

/**
 * From finished trades to a warning, a lower rank or a block, and back. A group is judged by its results after charges, with verified prices only. The finest group that has enough trades decides:
 * kind of trade and market where there is a record, otherwise index, direction and time of day. A block ends by itself and is then looked at again. Pure apart from the blocks it is given.
 */
public final class LessonRules {
    private LessonRules() {}

    public enum Level { NONE, WARN, PENALTY, BLOCK }
    /** minTrades, minDays: the least record for a block. maxAvgR: average that counts as losing. recent: how many of the latest trades must lose too. warnTrades, penaltyTrades: from here on a warning and a lower rank. recoveryTrades: new results needed to renew or lift a block. */
    public record Limits(int minTrades, int minDays, int recent, double maxAvgR, int lookbackDays, int blockDays, int warnTrades, int penaltyTrades, int recoveryTrades) {
        public static final Limits DEFAULT = new Limits(30, 10, 10, -0.3, 60, 5, 8, 15, 5);
        public Limits { minTrades = Math.max(8, minTrades); minDays = Math.max(1, minDays); recent = Math.max(3, Math.min(minTrades, recent)); maxAvgR = Double.isFinite(maxAvgR) ? Math.min(0, maxAvgR) : -0.3; lookbackDays = Math.max(5, lookbackDays); blockDays = Math.max(1, blockDays); warnTrades = Math.max(5, warnTrades); penaltyTrades = Math.max(warnTrades, penaltyTrades); recoveryTrades = Math.max(3, recoveryTrades); }
    }
    /** What a trade looks like for the lessons. family and regime may be null. */
    public record Context(String kind, String version, String symbol, String direction, Instant at, String family, String regime) {}
    public record Stat(int trades, int days, double avgR, double recentR) {}
    public static final class Block { public String key; public Instant from, until; public int times = 1; public boolean recovering; }
    public record Verdict(Level level, String key, String reason) { static final Verdict NONE = new Verdict(Level.NONE, null, null); }

    /** Five parts of the session: the opening half hour by itself, then morning, midday, afternoon and the last hour. */
    public static String window(Instant t) {
        int m = Candles.minuteOfDay(t); return m < 9 * 60 + 45 ? "09:15-09:45" : m < 11 * 60 ? "09:45-11:00" : m < 13 * 60 ? "11:00-13:00" : m < 14 * 60 + 30 ? "13:00-14:30" : "14:30-15:30";
    }
    /** From the finest group to the widest. */
    static List<String> keys(Context c) {
        String base = c.kind() + "|" + (c.version() == null ? "-" : c.version()) + "|" + c.symbol() + "|" + c.direction() + "|" + window(c.at()); var out = new ArrayList<String>();
        if (c.family() != null) { if (c.regime() != null && !"null".equals(c.regime())) out.add(base + "|" + c.family() + "|" + c.regime()); out.add(base + "|" + c.family()); } out.add(base); return out;
    }
    static Context context(ShadowTracker.Shadow s, String kind) { return new Context(kind, "scalper".equals(kind) ? s.version : null, s.underlyingSymbol, s.direction, s.created, "scalper".equals(kind) ? s.family : null, "scalper".equals(kind) ? s.regime : null); }

    private static double avg(List<Double> l) { return l.stream().mapToDouble(x -> x).average().orElse(0); }
    /** Trades per group, oldest first; stale, estimated, never observed and over-budget results are left out. */
    static Map<String, List<ShadowTracker.Shadow>> groups(List<ShadowTracker.Shadow> closed, Function<ShadowTracker.Shadow, String> kind, Instant now, Limits l) {
        var m = new TreeMap<String, List<ShadowTracker.Shadow>>(); var since = now.minus(Duration.ofDays(l.lookbackDays()));
        closed.stream().filter(ShadowTracker::trainable).filter(s -> !s.closed.isBefore(since) && s.underlyingSymbol != null && s.direction != null).sorted(Comparator.comparing((ShadowTracker.Shadow s) -> s.closed)).forEach(s -> { for (String k : keys(context(s, kind.apply(s)))) m.computeIfAbsent(k, x -> new ArrayList<>()).add(s); });
        return m;
    }
    static Stat stat(List<ShadowTracker.Shadow> l, int recent) { var r = l.stream().map(ShadowTracker::netR).toList(); return new Stat(r.size(), (int) l.stream().map(s -> Candles.day(s.created)).distinct().count(), avg(r), avg(r.subList(Math.max(0, r.size() - recent), r.size()))); }
    static Map<String, Stat> stats(Map<String, List<ShadowTracker.Shadow>> groups, Limits l) { var m = new TreeMap<String, Stat>(); groups.forEach((k, v) -> m.put(k, stat(v, l.recent()))); return m; }

    /** What the record alone asks for. A block needs everything at once: enough trades, enough days, a losing average, and the latest trades losing as well. */
    static Level wanted(Stat s, Limits l) {
        if (s == null || s.trades() < l.warnTrades() || s.avgR() > l.maxAvgR()) return Level.NONE;
        if (s.trades() >= l.minTrades() && s.days() >= l.minDays() && s.recentR() < 0) return Level.BLOCK;
        return s.trades() >= l.penaltyTrades() ? Level.PENALTY : Level.WARN;
    }
    /** Starts, ends and renews blocks. True when something changed. */
    static boolean step(Map<String, Block> blocks, Map<String, List<ShadowTracker.Shadow>> groups, Limits l, Instant now) {
        boolean changed = false;
        for (var e : groups.entrySet()) if (!blocks.containsKey(e.getKey()) && wanted(stat(e.getValue(), l.recent()), l) == Level.BLOCK) { var b = new Block(); b.key = e.getKey(); b.from = now; b.until = now.plus(Duration.ofDays(l.blockDays())); blocks.put(b.key, b); changed = true; }
        for (var it = blocks.values().iterator(); it.hasNext(); ) {
            var b = it.next(); var all = groups.getOrDefault(b.key, List.of()); var since = all.stream().filter(s -> s.created.isAfter(b.from)).map(ShadowTracker::netR).toList(); boolean enough = since.size() >= l.recoveryTrades(), over = !now.isBefore(b.until);
            if (b.recovering) { if (over) { it.remove(); changed = true; } continue; }
            if (!over && !(enough && avg(since) > 0)) continue; changed = true;
            if (over && enough && avg(since) < 0 && wanted(stat(all, l.recent()), l) == Level.BLOCK) { b.times++; b.from = now; b.until = now.plus(Duration.ofDays(l.blockDays())); } // the trades it kept out lost as well
            else { b.recovering = true; b.from = now; b.until = now.plus(Duration.ofDays(l.blockDays())); } // allowed again, with a lower rank for a while
        }
        return changed;
    }
    static Verdict judge(Context c, Map<String, Stat> stats, Map<String, Block> blocks, Limits l, Instant now) {
        var keys = keys(c);
        for (String k : keys) {
            var s = stats.get(k); var b = blocks.get(k); boolean on = b != null && now.isBefore(b.until); boolean enough = s != null && s.trades() >= l.minTrades() && s.days() >= l.minDays();
            if (on) return new Verdict(b.recovering ? Level.PENALTY : Level.BLOCK, k, text(k, s, b, l)); if (!enough) continue;
            var w = wanted(s, l); return w == Level.NONE ? Verdict.NONE : new Verdict(w == Level.BLOCK ? Level.PENALTY : w, k, text(k, s, null, l)); // a group with a record of its own is not blamed for a wider one
        }
        String k = keys.get(keys.size() - 1); var w = wanted(stats.get(k), l); return w == Level.NONE ? Verdict.NONE : new Verdict(w == Level.BLOCK ? Level.PENALTY : w, k, text(k, stats.get(k), null, l));
    }
    static String text(String key, Stat s, Block b, Limits l) {
        var p = key.split("\\|"); String t = String.format(Locale.ROOT, "%s %s between %s IST%s%s", p[2], p[3], p[4].replace("-", " and "), p.length > 5 ? ", " + com.marketai.strategy.ScalpFamily.rules(p[5]).label().toLowerCase(Locale.ROOT) : "", p.length > 6 ? ", market " + p[6].toLowerCase(Locale.ROOT).replace('_', ' ') : "");
        if (s != null) t += String.format(Locale.ROOT, ": %d verified trades on %d days averaged %.2fR after charges, the last %d %.2fR", s.trades(), s.days(), s.avgR(), Math.min(l.recent(), s.trades()), s.recentR()); return b == null ? t : t + (b.recovering ? "; allowed again on trial" : "; blocked") + " until " + ZonedDateTime.ofInstant(b.until, Candles.IST).toLocalDate();
    }
    /** What the trades made with the lessons and what they would have made without them, on the same trades. */
    static List<Map<String, Object>> compare(List<ShadowTracker.Shadow> closed) {
        var rows = closed.stream().filter(s -> s.lesson != null && ShadowTracker.trainable(s)).toList(); var out = new ArrayList<Map<String, Object>>();
        for (int max : new int[]{3, 2, 1}) { double sum = 0; int n = 0, won = 0, out1 = 0; double left = 0; for (var s : rows) { double r = ShadowTracker.netR(s); if (s.lesson <= max) { n++; sum += r; if (r > 0) won++; } else { out1++; left += r; } } var m = new LinkedHashMap<String, Object>(); m.put("name", max == 3 ? "Without lessons" : max == 2 ? "Without the blocked trades" : "Without blocked and lower-ranked trades"); m.put("trades", n); m.put("won", won); m.put("netR", sum); m.put("meanR", n == 0 ? null : sum / n); m.put("leftOut", out1); m.put("leftOutR", left); out.add(m); }
        return out;
    }
}
