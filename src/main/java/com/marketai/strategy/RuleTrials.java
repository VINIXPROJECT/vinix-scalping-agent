package com.marketai.strategy;

import com.marketai.ai.AiTrader;
import com.marketai.ai.LocalAgents;
import com.marketai.ai.LocalRules;

import java.util.*;

/**
 * The sets of scalper rules on the same candles. Every set decides and is checked by itself. Sets that choose exactly the same trade share one purchase, so price and exit are the same and only
 * the choice differs; a set that chooses another option, stop or kind gets a purchase of its own. A fact on the trade says for every set: BOUGHT, REFUSED (it looked and did not want it) or
 * APART (it could not choose: already in a trade of its own on this side, its limit for the day was reached, or it bought the same move in its own way). APART counts for nobody.
 * Research only. Pure.
 */
public final class RuleTrials {
    private RuleTrials() {}
    /** The rules of now are part of the name, so another version starts a record of its own. */
    public static final String VERSION = "scalp-rules-v2/" + LocalAgents.VERSION;
    static final int NEEDED = 50, DAYS = 10;
    public static final double BOUGHT = 1, APART = .5, REFUSED = 0;
    /** The minute the setup was seen: two purchases of the same move in the same minute are one setup. */
    public static final String CANDLE = "trial:candle";

    /** What one set wants to buy, after its own entry check. kind = as this set tells the kinds apart. */
    public record Wish(LocalRules rules, com.marketai.ai.ScalpAi.Decision dec, String kind) {
        String same() { return dec.put() + "|" + kind + "|" + dec.optionId() + "|" + dec.stop() + "|" + dec.target() + "|" + dec.timeStopMinutes(); }
    }
    public record Purchase(com.marketai.ai.ScalpAi.Decision dec, String kind, Map<String, Double> facts) { public boolean wants(LocalRules r) { return Double.valueOf(BOUGHT).equals(facts.get(r.fact())); } }
    /** busy says whether a set cannot buy on this side now. */
    public static List<Purchase> purchases(List<Wish> wishes, java.util.function.BiPredicate<LocalRules, Boolean> busy) {
        var groups = new LinkedHashMap<String, List<Wish>>(); for (var w : wishes) groups.computeIfAbsent(w.same(), k -> new ArrayList<>()).add(w); var out = new ArrayList<Purchase>();
        for (var g : groups.values()) {
            var first = g.get(0); boolean put = first.dec().put(); var facts = new LinkedHashMap<String, Double>(); boolean any = false;
            for (var r : LocalRules.ALL) {
                boolean here = g.stream().anyMatch(w -> w.rules().equals(r)), other = !here && wishes.stream().anyMatch(w -> w.rules().equals(r) && w.dec().put() == put), no = busy.test(r, put);
                facts.put(r.fact(), no || other ? APART : here ? BOUGHT : REFUSED); any |= here && !no;
            }
            if (any) out.add(new Purchase(first.dec(), first.kind(), facts));
        }
        return out;
    }
    /** mine = open and finished trades of this index. A set is held back by its own trades only, never by those of another set. */
    public static boolean busy(List<ShadowTracker.Shadow> mine, LocalRules r, boolean put, java.time.LocalDate today, int most) {
        var own = mine.stream().filter(s -> AiTrader.LAB_RULES.equals(s.strategy) && VERSION.equals(s.version) && s.facts != null && wants(s, r)).toList();
        return own.stream().anyMatch(s -> "OPEN".equals(s.status) && (put ? "PE" : "CE").equals(s.direction)) || own.stream().filter(s -> s.created != null && today.equals(com.marketai.audit.Candles.day(s.created))).count() >= most;
    }
    /** How often each set wanted a trade today and how often its own entry check said no. In memory, for the page. */
    public static final class Stops {
        private final Map<String, int[]> n = new LinkedHashMap<>(); private java.time.LocalDate day;
        private void roll(java.time.Instant now) { var d = com.marketai.audit.Candles.day(now); if (!d.equals(day)) { day = d; n.clear(); } }
        public synchronized void said(LocalRules r, String no, java.time.Instant now) { roll(now); var x = n.computeIfAbsent(r.id(), k -> new int[2]); x[0]++; if (no != null) x[1]++; }
        public synchronized List<Map<String, Object>> view(java.time.Instant now) { roll(now); return LocalRules.ALL.stream().map(r -> { var x = n.getOrDefault(r.id(), new int[2]); return Map.<String, Object>of("name", r.label(), "wanted", x[0], "refused", x[1]); }).toList(); }
    }

    static boolean counts(ShadowTracker.Shadow s) { return AiTrader.LAB_RULES.equals(s.strategy) && VERSION.equals(s.version) && s.facts != null && ShadowTracker.trainable(s); }
    private static boolean wants(ShadowTracker.Shadow s, LocalRules r) { return Double.valueOf(BOUGHT).equals(s.facts.get(r.fact())); }
    /** A break that never got half its risk in front and lost: the level did not really break. */
    static boolean falseBreak(ShadowTracker.Shadow s) { if (!ScalpFamily.BREAKOUT.equals(s.family)) return false; var x = ExitTrials.excursion(s); return ShadowTracker.netR(s) < 0 && x != null && x.mfe() < .5; }

    private static Map<String, Object> line(LocalRules r, List<ShadowTracker.Shadow> all) {
        double net = 0, up = 0, down = 0, eq = 0, top = 0, dd = 0, avoided = 0, missed = 0, inr = 0; int n = 0, chose = 0, won = 0, breaks = 0, fake = 0, missedWins = 0;
        for (var s : all) {
            if (Double.valueOf(APART).equals(s.facts.get(r.fact()))) continue; chose++;
            double v = ShadowTracker.netR(s); if (!wants(s, r)) { if (v < 0) avoided -= v; else if (v > 0) { missed += v; missedWins++; } continue; }
            n++; net += v; inr += ShadowTracker.netInr(s); if (v > 0) { won++; up += v; } else down -= v; eq += v; top = Math.max(top, eq); dd = Math.max(dd, top - eq); if (ScalpFamily.BREAKOUT.equals(s.family)) { breaks++; if (falseBreak(s)) fake++; }
        }
        var m = new LinkedHashMap<String, Object>(); m.put("id", r.id()); m.put("name", r.label()); m.put("setups", chose); m.put("trades", n); m.put("won", won); m.put("netInr", inr); m.put("meanR", n == 0 ? null : net / n); m.put("netR", net); m.put("profitFactor", down > 0 ? up / down : null); m.put("breaks", breaks); m.put("falseBreakPct", breaks == 0 ? null : fake * 100.0 / breaks); m.put("drawdownR", dd); m.put("avoidedLossR", avoided); m.put("missedGainR", missed); m.put("missedWins", missedWins); return m;
    }
    private static int setups(List<ShadowTracker.Shadow> all) { return (int) all.stream().map(s -> s.facts.get(CANDLE) == null ? (Object) s.id : s.underlyingSymbol + "|" + s.direction + "|" + s.facts.get(CANDLE)).distinct().count(); }
    /** laterMeanR and laterTrades: the same on the later 40% of the setups only. A set that is better there too deserves a closer look; the app never switches by itself. */
    public static Map<String, Object> report(List<ShadowTracker.Shadow> closed) {
        var all = closed.stream().filter(RuleTrials::counts).sorted(Comparator.comparing((ShadowTracker.Shadow s) -> s.created)).toList(); var later = all.subList((int) Math.floor(all.size() * .6), all.size()); long days = all.stream().map(s -> com.marketai.audit.Candles.day(s.created)).distinct().count();
        var rows = new ArrayList<Map<String, Object>>(); for (var r : LocalRules.ALL) { var m = line(r, all); var x = line(r, later); m.put("laterMeanR", x.get("meanR")); m.put("laterTrades", x.get("trades")); rows.add(m); }
        var m = new LinkedHashMap<String, Object>(); m.put("version", VERSION); int setups = setups(all); m.put("setups", setups); m.put("days", days); m.put("needed", NEEDED); m.put("neededDays", DAYS); m.put("enough", setups >= NEEDED && days >= DAYS); m.put("rows", rows); return m;
    }
}
