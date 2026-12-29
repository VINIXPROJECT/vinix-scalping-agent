package com.marketai.signal;

import com.marketai.audit.*;
import com.marketai.controller.NseOptionsController;
import com.marketai.flow.FlowBoard;
import com.marketai.notice.Notices;
import com.marketai.phase4.Journal;
import com.marketai.phase4.Telegram;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * EMA crosses (5-minute, 15-minute and daily candles) and the VWAP picture of the three indices. Tells every new cross once, keeps their history, and offers ideas that the
 * runner may follow on paper. It cannot place an order, and the existing scalper does not read it.
 */
@Service
public class SignalDesk {
    public static final String VWAP = "VWAP", EMA = "EMA", CROSS = "CROSS", VWAP_VERSION = "vwap-2", EMA_VERSION = "ema-2", CROSS_VERSION = "cross-2";
    public static final List<String> FRAMES = List.of("5 min", "15 min", "1 day");

    public static final class Event { public String key, symbol, underlying, frame, name; public boolean up, major; public Instant candle, seen; public double price, fast, slow; }
    public static final class History { public List<Event> items = new ArrayList<>(); }
    /** An idea on the index. refusal null = may be followed on paper; otherwise it is only shown, with the reason. */
    public record Idea(String kind, String version, boolean put, double stop, double target, int minutes, int score, String setup, String why, List<String> reasons, String refusal) {}

    static final String STATE = "ema-crosses-v1"; static final int KEEP = 300, MINUTES = 15; static final double REWARD = 1.6;

    private final AuditData data; private final NseOptionsController nse; private final FlowBoard flow; private final Notices notices; private final Telegram telegram; private final Journal journal;
    private final List<String> keys; private final History history = new History();
    private record Bars(LocalDate day, List<Ohlcv> quarter, List<Ohlcv> daily) {}
    private final Map<String, Bars> longBars = new ConcurrentHashMap<>(); private final Map<String, Instant> retry = new ConcurrentHashMap<>();
    private final Map<String, List<Ohlcv>> fives = new ConcurrentHashMap<>(); private final Map<String, Map<String, EmaCross.State>> ema = new ConcurrentHashMap<>(); private final Map<String, Seen> vwap = new ConcurrentHashMap<>();
    /** A VWAP reading with where it came from: which index it speaks for, the future it was read from, and the last candle in it. */
    record Seen(String index, String future, Instant candle, VwapRead.State state) {}
    /** Oldest reading that may still be used: a 1-minute candle that ended three minutes ago; a 5-minute candle whose successor should have arrived long since. */
    static final int VWAP_AGE = 180, EMA_AGE = 420;
    private final Map<String, Map<String, Object>> lastIdea = new ConcurrentHashMap<>(); private volatile Instant at;

    public SignalDesk(AuditData data, NseOptionsController nse, FlowBoard flow, Notices notices, Telegram telegram, Journal journal,
                      @Value("${strategy.underlyings:NSE_INDEX|Nifty 50,NSE_INDEX|Nifty Bank,BSE_INDEX|SENSEX}") String underlyings) {
        this.data = data; this.nse = nse; this.flow = flow; this.notices = notices; this.telegram = telegram; this.journal = journal;
        this.keys = Arrays.stream(underlyings.split(",")).map(String::trim).filter(k -> k.contains("_INDEX|")).toList();
        try { journal.load(STATE, History.class).ifPresent(h -> history.items.addAll(h.items)); } catch (RuntimeException ignored) { }
        try { journal.load(USED, Used.class).ifPresent(u -> { if (u.items() != null) used.putAll(u.items()); }); } catch (RuntimeException ignored) { }
        try { journal.load(OUTCOMES, Kept.class).ifPresent(o -> outcomes.addAll(o.items())); } catch (RuntimeException ignored) { }
    }

    public List<String> keys() { return keys; }
    public Instant checkedAt() { return at; }
    public static String symbol(String key) { String n = key.substring(key.indexOf('|') + 1); return n.equals("Nifty 50") ? "NIFTY" : n.equals("Nifty Bank") ? "BANKNIFTY" : n.toUpperCase(Locale.ROOT); }

    @Scheduled(scheduler = "agents", initialDelay = 60_000, fixedDelay = 20_000)
    public void refresh() {
        var now = Instant.now(); boolean open = Candles.isSession(now);
        for (String k : keys) try {
            if (!open && ema.containsKey(k)) continue; // nothing new after the close
            loadLong(k, now); look(k, now);
        } catch (RuntimeException ignored) { }
        if (open) at = now;
    }

    /** 15-minute and daily candles for the long averages, once a day. Three small requests per index. */
    private void loadLong(String k, Instant now) {
        var day = Candles.day(now); var have = longBars.get(k);
        if (have != null && have.day().equals(day) || retry.getOrDefault(k, Instant.EPOCH).isAfter(now)) return;
        try {
            var quarter = data.candles(k, "minutes", 15, day.minusDays(29), day.minusDays(1)); var daily = data.candles(k, "days", 1, day.minusDays(900), day.minusDays(1));
            longBars.put(k, new Bars(day, quarter, Candles.before(daily, day)));
        } catch (RuntimeException e) { retry.put(k, now.plusSeconds(300)); }
    }

    private void look(String k, Instant now) {
        var p = data.get(k, true, 20); if (p == null) return;
        var day = Candles.day(now); var done = p.minutes().stream().filter(b -> !b.time().plusSeconds(60).isAfter(now)).toList();
        var states = new LinkedHashMap<String, EmaCross.State>(); var bars5 = Candles.aggregate(done, 5, now); fives.put(k, List.copyOf(bars5)); var five = EmaCross.read(bars5); if (five != null) states.put("5 min", five);
        var more = longBars.get(k);
        if (more != null && more.day().equals(day)) {
            var q = new ArrayList<>(Candles.before(more.quarter(), day)); q.addAll(Candles.aggregate(Candles.forDay(done, day), 15, now)); var s = EmaCross.read(q); if (s != null) states.put("15 min", s);
            var d = EmaCross.read(more.daily()); if (d != null) states.put("1 day", d);
        }
        ema.put(k, states);
        for (var e : states.entrySet()) for (var c : e.getValue().last()) if (c.barsAgo() <= 1 && (Candles.day(c.at()).equals(day) || e.getKey().equals("1 day"))) tell(k, e.getKey(), c, now);
        String f = nse.futures().get(k); var fp = f == null ? null : data.get(f, true, 30);
        var bars = fp == null ? List.<Ohlcv>of() : Candles.forDay(fp.minutes(), day).stream().filter(b -> !b.time().plusSeconds(60).isAfter(now)).toList();
        var v = MarketDataQualityGuard.problem(bars, true) != null || bars.get(bars.size() - 1).time().plusSeconds(240).isBefore(now) ? null : VwapRead.read(bars, Candles.averageRange(bars, 14));
        if (v == null) vwap.remove(k); else vwap.put(k, new Seen(k, f, bars.get(bars.size() - 1).time(), v));
    }

    /** Checked again at the moment of use, because a refresh can fail or stop. Null = fine, otherwise why the reading must not be used. Pure. */
    static String vwapProblem(Seen s, String index, String future, Instant now) {
        if (s == null) return "VWAP_UNKNOWN";
        if (!index.equals(s.index()) || future == null || !future.equals(s.future())) return "VWAP_MISMATCH"; // another index, or the contract rolled over
        long age = now.getEpochSecond() - s.candle().getEpochSecond() - 60;
        return age > VWAP_AGE || age < -60 || !Candles.day(s.candle()).equals(Candles.day(now)) ? "VWAP_STALE" : null;
    }
    /** The same for the 5-minute averages: today's candle, on a 5-minute mark, not older than its successor's due time. */
    static String emaProblem(EmaCross.State s, Instant now) {
        if (s == null) return "EMA_UNKNOWN"; long start = s.at().getEpochSecond(), age = now.getEpochSecond() - start - 300;
        return Math.floorMod(start, 300L) != 0 ? "EMA_MISMATCH" : age > EMA_AGE || age < -60 || !Candles.day(s.at()).equals(Candles.day(now)) ? "EMA_STALE" : null;
    }
    /** For the normal scalper's record only, never for its decision: 1 = price is on the trade's side of VWAP, -1 = against, 0 = on it; and the share of EMA pairs on its side. Unknown or old = left out. */
    public Map<String, Double> context(String k, boolean put, Instant now) {
        var m = new HashMap<String, Double>(); var v = vwap.get(k); if (vwapProblem(v, k, nse.futures().get(k), now) == null) m.put("ctxVwap", (double) (put ? -v.state().side() : v.state().side()));
        var five = ema.getOrDefault(k, Map.of()).get("5 min"); if (emaProblem(five, now) == null && five.known() >= LabScore.PAIRS_NEEDED) m.put("ctxEma", five.agreeing(!put) / (double) EmaCross.SHORT); return m;
    }

    /** One message and one history line per cross; the key is the cross itself, so a restart does not repeat it. */
    private void tell(String k, String frame, EmaCross.Cross c, Instant now) {
        String key = "ema|" + k + "|" + frame + "|" + c.fast() + "/" + c.slow() + "|" + c.up() + "|" + c.at();
        synchronized (history) {
            if (history.items.stream().anyMatch(x -> key.equals(x.key))) return;
            var e = new Event(); e.key = key; e.symbol = symbol(k); e.underlying = k; e.frame = frame; e.name = c.name(); e.up = c.up(); e.major = c.major(); e.candle = c.at(); e.seen = now; e.price = c.price(); e.fast = c.fastValue(); e.slow = c.slowValue();
            history.items.add(e); while (history.items.size() > KEEP) history.items.remove(0);
            try { journal.save(STATE, history); } catch (RuntimeException ignored) { }
        }
        String text = String.format(Locale.ROOT, "%s, %s candles, at %.2f; candle of %s, EMA %d %.2f, EMA %d %.2f", symbol(k), frame, c.price(), c.at().atZone(ZoneId.of("Asia/Kolkata")).format(java.time.format.DateTimeFormatter.ofPattern(frame.equals("1 day") ? "d MMM" : "HH:mm", Locale.ROOT)), c.fast(), c.fastValue(), c.slow(), c.slowValue());
        boolean fresh = notices.add(c.major() ? c.up() ? "Golden Cross" : "Death Cross" : "EMA cross", c.up() ? "GOOD" : "BAD", symbol(k) + ": " + c.name(), text + (c.major() ? ". EMA 50 is now " + (c.up() ? "above" : "below") + " EMA 200." : "."), symbol(k), key, now);
        if (fresh && c.major() && telegram != null) try { telegram.send("VINIX: " + c.name() + " on " + text + (frame.equals("5 min") ? ". The paper test follows it only when its other checks agree. Never a real order." : ". Information only, no order.")); } catch (RuntimeException ignored) { }
    }

    // ------------------------------------------------------------------ ideas for the paper runner
    /** What the VWAP and EMA rules see on this index now: at most one idea each. facts and premium come from the runner. spot and range1: the index and its normal candle. */
    public List<Idea> ideas(String k, double spot, double range1, Instant now, java.util.function.Function<Boolean, Map<String, Double>> facts, java.util.function.Function<Boolean, Double> premium, String regime) {
        EmaCross.Cross emaCross = null; var out = new ArrayList<Idea>(); var five = ema.getOrDefault(k, Map.of()).get("5 min"); String oldEma = emaProblem(five, now); if (oldEma != null) five = null;
        var seen = vwap.get(k); String oldVwap = vwapProblem(seen, k, nse.futures().get(k), now); var v = oldVwap == null ? seen.state() : null; Integer poc = poc(k);
        if (seen != null && v == null) out.add(new Idea(VWAP, VWAP_VERSION, false, Double.NaN, Double.NaN, 0, 0, null, "The VWAP reading is too old or from another contract", List.of(), oldVwap));
        if (v != null) {
            if (v.kind() == VwapRead.Kind.NONE || v.choppy()) out.add(new Idea(VWAP, VWAP_VERSION, v.side() < 0, Double.NaN, Double.NaN, 0, 0, null, v.text(), List.of(), v.choppy() ? "CHOPPY" : "NO_SETUP"));
            else out.add(build(VWAP, VWAP_VERSION, v.side() < 0, spot, range1, Math.abs(v.price() - v.stop()), title(v.kind()), v.text(), 1, v.side() * v.slope(), five, facts, premium, poc));
        }
        if (five != null) {
            var c = five.fresh(13, 26, 0); if (c == null) { var q = five.fresh(5, 13, 0); if (q != null && Boolean.valueOf(q.up()).equals(five.isAbove(13, 26))) c = q; }
            boolean recent = c != null && five.at().plusSeconds(600).isAfter(now); // stricter than emaProblem: the candle ended less than five minutes ago
            if (recent) {
                emaCross = c;
                if (v == null || v.side() != (c.up() ? 1 : -1)) out.add(new Idea(EMA, EMA_VERSION, !c.up(), Double.NaN, Double.NaN, 0, 0, c.name(), c.name() + " on 5-minute candles", List.of(), v == null ? "VWAP_UNKNOWN" : "AGAINST_VWAP"));
                else if (v.choppy()) out.add(new Idea(EMA, EMA_VERSION, !c.up(), Double.NaN, Double.NaN, 0, 0, c.name(), c.name() + ", but " + v.text(), List.of(), "CHOPPY"));
                else out.add(build(EMA, EMA_VERSION, !c.up(), spot, range1, 1.6 * range1, c.name(), c.name() + " on 5-minute candles, price on the right side of VWAP", 0.6, v.side() * v.slope(), five, facts, premium, poc));
            }
        }
        var big = CrossRule.read(fives.get(k), spot, regime, now); // Golden or Death Cross, with its own rules
        if (big == null) crossFacts.remove(k); else { crossFacts.put(k, big.facts()); out.add(cross(big, facts, premium)); }
        ids.keySet().removeIf(x -> x.startsWith(k + "|")); if (big != null) ids.put(k + "|" + CROSS, big.id()); if (emaCross != null) ids.put(k + "|" + EMA, CrossRule.id(emaCross));
        for (var i : out) lastIdea.put(k + "|" + i.kind(), describe(k, i, now));
        return out;
    }

    /** The last questions before a paper trade. Order flow does not decide here: it is written down, so both kinds can be compared later. */
    static Idea cross(CrossRule.Read c, java.util.function.Function<Boolean, Map<String, Double>> facts, java.util.function.Function<Boolean, Double> premium) {
        String why = c.cross().name() + " on 5-minute candles", no = c.problem(); var reasons = new ArrayList<String>();
        if (no == null) {
            Double p = premium.apply(c.put()), ahead = facts.apply(c.put()).get("zoneAhead");
            no = p == null || !Double.isFinite(p) ? "the option's move of the last minute is not known" : p <= 0 ? "the option is not rising with the index" : ahead != null && ahead > 0 && ahead < 1.2 ? "a zone on the other side is right in the way" : null;
            reasons.add("the averages are moving apart and point this way"); reasons.add("the stop is behind the last " + (c.put() ? "high" : "low"));
        }
        return new Idea(CROSS, CROSS_VERSION, c.put(), c.stop(), c.target(), CrossRule.MINUTES, c.score(), c.cross().name(), why, List.copyOf(reasons), no);
    }

    /* Which crosses have had their paper trade. Kept in the database, so neither a restart nor a cleared trade list can trade one twice. */
    static final String USED = "cross-used-v1"; public record Used(Map<String, String> items) {}
    private final Map<String, String> used = new LinkedHashMap<>(), ids = new ConcurrentHashMap<>();
    private final Map<String, Map<String, Double>> crossFacts = new ConcurrentHashMap<>();
    /** How far apart, how steep and how direct it was: for the record and the learning data. */
    public Map<String, Double> crossFacts(String k) { return crossFacts.getOrDefault(k, Map.of()); }
    /** The cross behind the newest idea of this kind; null when it has none. */
    public String crossId(String k, String kind) { return ids.get(k + "|" + kind); }
    public boolean traded(String k, String kind, String id) { synchronized (used) { return used.containsKey(k + "|" + kind + "|" + id); } }
    public void markTraded(String k, String kind, String id, Instant now) {
        synchronized (used) { used.put(k + "|" + kind + "|" + id, now.toString()); while (used.size() > 400) used.remove(used.keySet().iterator().next()); try { journal.save(USED, new Used(new LinkedHashMap<>(used))); } catch (RuntimeException ignored) { } }
    }

    private static Idea build(String kind, String version, boolean put, double spot, double range1, double risk, String setup, String why, double candle, double slope, EmaCross.State five,
                              java.util.function.Function<Boolean, Map<String, Double>> facts, java.util.function.Function<Boolean, Double> premium, Integer poc) {
        var f = facts.apply(put); boolean fresh = five != null && five.last().stream().anyMatch(c -> !c.major() && c.up() != put && c.barsAgo() <= 2);
        var r = LabScore.of(new LabScore.Input(candle, slope, five == null ? 0 : five.known(), five == null ? 0 : five.agreeing(!put), fresh, f.get("flowAgree"), f.get("futDelta5m"), poc == null ? null : put ? -poc : poc, f.get("zoneBehind"), f.get("zoneAhead"), premium.apply(put)));
        double d = Math.max(risk, 0.8 * range1); int s = put ? -1 : 1; String no = d > 2.8 * range1 ? "the stop would be too far away" : r.refusal();
        return new Idea(kind, version, put, spot - s * d, spot + s * REWARD * d, MINUTES, r.score(), setup, why, r.reasons(), no);
    }
    private static String title(VwapRead.Kind k) { return "VWAP " + k.name().toLowerCase(Locale.ROOT); }
    private Integer poc(String k) { var r = flow == null ? null : flow.row(k, Instant.now()); return r == null ? null : r.flow().signs().stream().filter(s -> s.name().equals("busiest price")).map(s -> (Integer) s.dir()).findFirst().orElse(null); }

    private static Map<String, Object> describe(String k, Idea i, Instant now) {
        var m = new LinkedHashMap<String, Object>(); m.put("at", now.toString()); m.put("symbol", symbol(k)); m.put("kind", i.kind()); m.put("version", i.version()); m.put("put", i.put()); m.put("setup", i.setup()); m.put("why", i.why()); m.put("reasons", i.reasons());
        m.put("score", i.setup() == null || Double.isNaN(i.stop()) ? null : i.score()); m.put("refusal", i.refusal()); m.put("stop", Double.isNaN(i.stop()) ? null : i.stop()); m.put("target", Double.isNaN(i.target()) ? null : i.target()); return m;
    }

    /** Every idea with a setup and what became of it (null = followed on paper), for the suggestions page. The newest 200, also after a restart. The same answer to the same setup within ten minutes is one entry with a count, so it is counted once. */
    public record Outcome(String id, Instant at, String symbol, Idea idea, String notTaken, int times) {}
    public record Kept(List<Outcome> items) {}
    static final String OUTCOMES = "lab-outcomes-v1"; private final ArrayDeque<Outcome> outcomes = new ArrayDeque<>();
    public void outcome(String k, Idea i, String notTaken, Instant now) {
        synchronized (outcomes) {
            if (i.setup() == null) return; // nothing was there: shown on the VWAP card only
            Outcome was = outcomes.stream().filter(o -> notTaken != null && notTaken.equals(o.notTaken()) && o.symbol().equals(symbol(k)) && o.idea().kind().equals(i.kind()) && o.idea().put() == i.put() && i.setup().equals(o.idea().setup()) && o.at().plusSeconds(600).isAfter(now)).findFirst().orElse(null);
            if (was != null) outcomes.remove(was);
            outcomes.addFirst(new Outcome(was == null ? "lab|" + symbol(k) + "|" + i.kind() + "|" + now : was.id(), now, symbol(k), i, notTaken, was == null ? 1 : was.times() + 1)); while (outcomes.size() > 200) outcomes.removeLast();
            try { journal.save(OUTCOMES, new Kept(List.copyOf(outcomes))); } catch (RuntimeException ignored) { }
        }
        var m = lastIdea.get(k + "|" + i.kind()); if (m != null) { var c = new LinkedHashMap<>(m); c.put("result", notTaken == null ? "Followed on paper" : notTaken); lastIdea.put(k + "|" + i.kind(), c); }
    }
    public List<Outcome> outcomes() { synchronized (outcomes) { return List.copyOf(outcomes); } }

    // ------------------------------------------------------------------ for the page
    public Map<String, Object> view() {
        var rows = new ArrayList<Map<String, Object>>(); var active = new ArrayList<Map<String, Object>>(); var vw = new ArrayList<Map<String, Object>>(); var now = Instant.now(); Map<String, String> futures; try { futures = nse.futures(); } catch (RuntimeException e) { futures = Map.of(); }
        for (String k : keys) {
            var states = ema.getOrDefault(k, Map.of());
            for (String f : FRAMES) {
                var s = states.get(f); var m = new LinkedHashMap<String, Object>(); m.put("symbol", symbol(k)); m.put("frame", f); m.put("candle", s == null ? null : s.at().toString()); m.put("price", s == null ? null : s.price());
                var values = new LinkedHashMap<String, Object>(); for (int p : EmaCross.PERIODS) values.put(String.valueOf(p), s == null ? null : s.values().get(p)); m.put("ema", values);
                m.put("above", s == null ? Map.of() : s.above()); m.put("known", s == null ? 0 : s.known()); m.put("problem", f.equals("5 min") ? emaProblem(s, now) : s == null ? "EMA_UNKNOWN" : null); var c = s == null || s.last().isEmpty() ? null : s.last().get(0);
                m.put("last", c == null ? null : cross(k, f, c)); rows.add(m);
                if (s != null) { // where EMA 50 stands against EMA 200 is a state; a Golden or Death Cross is the moment it changed
                    Boolean g = s.isAbove(50, 200); var a = new LinkedHashMap<String, Object>(); a.put("symbol", symbol(k)); a.put("frame", f); a.put("above", g); a.put("ema50", s.values().get(50)); a.put("ema200", s.values().get(200)); a.put("candle", s.at().toString());
                    var big = s.last().stream().filter(EmaCross.Cross::major).findFirst().orElse(null); a.put("event", big == null ? null : big.name()); a.put("eventUp", big == null ? null : big.up()); a.put("eventAt", big == null ? null : big.at().toString()); a.put("eventNew", big != null && big.barsAgo() <= 1); active.add(a);
                }
            }
            var seen = vwap.get(k); String old = vwapProblem(seen, k, futures.get(k), now); var v = seen == null ? null : seen.state(); var m = new LinkedHashMap<String, Object>(); m.put("symbol", symbol(k)); m.put("known", v != null); m.put("problem", old); m.put("source", symbol(k) + " future, 1-minute candles");
            if (v != null) { m.put("candle", seen.candle().toString()); m.put("ageSeconds", Math.max(0, now.getEpochSecond() - seen.candle().getEpochSecond() - 60)); m.put("price", v.price()); m.put("vwap", v.vwap()); m.put("side", v.side()); m.put("distance", v.distance()); m.put("crossings", v.crossings()); m.put("choppy", v.choppy()); m.put("kind", v.kind().name()); m.put("text", v.text()); }
            m.put("idea", lastIdea.get(k + "|" + VWAP)); m.put("emaIdea", lastIdea.get(k + "|" + EMA)); vw.add(m);
        }
        var out = new LinkedHashMap<String, Object>(); out.put("at", at == null ? null : at.toString()); out.put("ema", rows); out.put("major", active); out.put("vwap", vw);
        synchronized (history) { var l = new ArrayList<>(history.items); Collections.reverse(l); out.put("history", List.copyOf(l.subList(0, Math.min(60, l.size())))); }
        return out;
    }
    private static Map<String, Object> cross(String k, String f, EmaCross.Cross c) { var m = new LinkedHashMap<String, Object>(); m.put("name", c.name()); m.put("up", c.up()); m.put("at", c.at().toString()); m.put("price", c.price()); m.put("barsAgo", c.barsAgo()); return m; }
}
