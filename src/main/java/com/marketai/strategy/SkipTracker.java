package com.marketai.strategy;

import com.marketai.audit.Candles;
import com.marketai.market.MarketTickService;
import com.marketai.phase4.Journal;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;

/**
 * Records every look of the AI scalper in a fixed shape (what the AI saw, what it decided, a coded reason), and for each
 * look measures where the index went 10 and 20 minutes later. That shows whether the skips saved money or missed moves,
 * and which reason codes were right most often. It costs no AI calls and never decides a trade.
 */
@Service
public class SkipTracker {
    /** One look. Moves are index points after the look (null until measured). */
    public static class Look {
        public Instant at;
        public String symbol, underlyingKey;
        /** CALL, PUT, SKIP, REJECTED (the AI's answer broke a rule) or NO_ANSWER. */
        public String decision;
        /** Why: the AI's code for a skip, or the rejection reason; null for a taken trade. */
        public String code;
        public String reason, regime, trend5m;
        public double spot, atr1, minutesLeft;
        public Double vwapAtr;
        public boolean failedBreakout, failedBreakdown;
        public Double move10, move20;
        /**
         * The trade that was NOT taken, followed as if it had been: the option the AI could have bought in the direction the averages pointed (lean), stop 1.5 and
         * target 2.25 normal 1-minute ranges away, out after 20 minutes. verdict: CORRECT (it lost money after charges), MISSED (it reached the target with a
         * profit), NEUTRAL (neither, or no direction to trade), UNVERIFIED (prices were missing). It is a yardstick, not a claim about what the AI would have done.
         */
        public String lean, simKey, simOutcome, verdict;
        public double simAsk, simStop, simTarget, simNetInr;
        public int simQty;
        public Instant simSeen;
        /** Local scalper: the setup that was left out, with its own stop, target and time, and the facts a model would have seen. simRiskInr = what its stop would have cost. */
        public String family, version; public Map<String, Double> facts; public int simMinutes; public double simRiskInr;
        /** Only for LOW_ROOM: the numbers of the refusal. fullOutcome: what happened to the same trade with its normal target, as if the level had not been there: Target, Stop, Time or No prices. */
        public Room room; public String fullOutcome; public double fullNetInr; public Instant fullSeen;
    }

    static final double SIM_STOP_ATR = 1.5, SIM_TARGET_ATR = 2.25;
    static final int SIM_MINUTES = 20, SIM_GAP_SECONDS = 60;

    /** "CE", "PE" or null: which way the averages point. Pure. */
    public static String leanOf(boolean ema9AboveEma21, Double vwapAtr) {
        if (vwapAtr == null || vwapAtr == 0) return null;
        return ema9AboveEma21 && vwapAtr > 0 ? "CE" : !ema9AboveEma21 && vwapAtr < 0 ? "PE" : null;
    }

    /** Sets up the hypothetical trade for a skipped look. No option or no direction: the skip is neutral. */
    public static void simulate(Look l, String lean, String optionKey, double ask, int lot) {
        l.lean = lean;
        if (lean == null || optionKey == null || !(ask > 0) || lot <= 0 || !(l.atr1 > 0)) { l.verdict = "NEUTRAL"; return; }
        int up = "CE".equals(lean) ? 1 : -1;
        l.simKey = optionKey; l.simAsk = ask; l.simQty = lot; l.simSeen = l.at;
        l.simStop = l.spot - up * SIM_STOP_ATR * l.atr1; l.simTarget = l.spot + up * SIM_TARGET_ATR * l.atr1;
    }

    /** Follows a left-out setup with its own levels instead of the general yardstick. */
    public static void simulateSetup(Look l, boolean put, String optionKey, double ask, double delta, int lot, double stop, double target, int minutes, String family, String version, Map<String, Double> facts) {
        l.lean = put ? "PE" : "CE"; l.family = family; l.version = version; l.facts = facts;
        if (optionKey == null || !(ask > 0) || lot <= 0 || !Double.isFinite(stop) || !Double.isFinite(target) || minutes <= 0) { l.verdict = "NEUTRAL"; return; }
        l.simKey = optionKey; l.simAsk = ask; l.simQty = lot; l.simSeen = l.at; l.simStop = stop; l.simTarget = target; l.simMinutes = minutes;
        l.simRiskInr = Math.min(ask, Math.abs(delta) * Math.abs(l.spot - stop) * 1.25) * lot;
    }

    /** Every left-out local setup whose result is known, for the training file. */
    public synchronized List<Look> finishedSetups() { return items.stream().filter(l -> l.facts != null && l.simOutcome != null && !"UNVERIFIED".equals(l.verdict) && l.simRiskInr > 0).toList(); }

    /** One step of the hypothetical trade; px or bid is 0 when there is no fresh price. Returns true when it is decided. Pure. */
    static boolean step(Look l, double px, double bid, Instant now) {
        if (l.simKey == null || l.verdict != null) return false;
        if (px <= 0 || bid <= 0) {
            if (l.simSeen != null && now.isAfter(l.simSeen.plusSeconds(SIM_GAP_SECONDS))) { l.simOutcome = "No prices"; l.verdict = "UNVERIFIED"; return true; }
            return false;
        }
        l.simSeen = now;
        boolean up = "CE".equals(l.lean);
        String out = (up ? px <= l.simStop : px >= l.simStop) ? "Stop" : (up ? px >= l.simTarget : px <= l.simTarget) ? "Target"
                : !now.isBefore(l.at.plusSeconds(60L * (l.simMinutes > 0 ? l.simMinutes : SIM_MINUTES))) ? "Time" : null;
        if (out == null) return false;
        l.simOutcome = out;
        l.simNetInr = (bid - l.simAsk) * l.simQty - com.marketai.audit.CostModel.forKey(l.simKey).roundTrip(l.simAsk, bid, l.simQty);
        l.verdict = l.simNetInr <= 0 ? "CORRECT" : "Target".equals(out) ? "MISSED" : "NEUTRAL";
        return true;
    }

    /**
     * Was the level really in the way? The same option trade, but aiming for the normal target behind the level. One step; true when it is decided. Pure.
     */
    static boolean full(Look l, double px, double bid, Instant now) {
        if (l.room == null || l.room.fullTarget() == null || l.simKey == null || l.fullOutcome != null) return false;
        if (l.fullSeen == null) l.fullSeen = l.at;
        if (px <= 0 || bid <= 0) { if (now.isAfter(l.fullSeen.plusSeconds(SIM_GAP_SECONDS))) { l.fullOutcome = "No prices"; return true; } return false; }
        if (now.isAfter(l.fullSeen.plusSeconds(SIM_GAP_SECONDS))) { l.fullOutcome = "No prices"; return true; } // a gap: the stop or the target may have been passed unseen
        l.fullSeen = now; boolean up = !l.room.put(); double stop = l.room.stop(), target = l.room.fullTarget();
        String out = (up ? px <= stop : px >= stop) ? "Stop" : (up ? px >= target : px <= target) ? "Target" : !now.isBefore(l.at.plusSeconds(60L * (l.simMinutes > 0 ? l.simMinutes : SIM_MINUTES))) ? "Time" : null;
        if (out == null) return false;
        l.fullOutcome = out; l.fullNetInr = (bid - l.simAsk) * l.simQty - com.marketai.audit.CostModel.forKey(l.simKey).roundTrip(l.simAsk, bid, l.simQty); return true;
    }

    /** Below this many finished cases the figures are shown, but nothing should be concluded from them. */
    static final int ROOM_NEEDED = 30;
    /** The LOW_ROOM refusals and what became of them, per index and per reward-to-risk. The same refusal within ten minutes is one case: the first one. */
    static Map<String, Object> roomView(List<Look> items) {
        var first = new ArrayList<Look>(); var last = new HashMap<String, Instant>();
        for (Look l : items) { if (l.room == null) continue; String k = l.symbol + l.room.put(); var was = last.put(k, l.at); if (was == null || was.plusSeconds(600).isBefore(l.at)) first.add(l); }
        var out = new LinkedHashMap<String, Object>(); var rows = new ArrayList<Map<String, Object>>(); rows.add(roomRow("All", first));
        for (String s : new TreeSet<>(first.stream().map(l -> l.symbol).toList())) rows.add(roomRow(s, first.stream().filter(l -> s.equals(l.symbol)).toList()));
        var bands = new ArrayList<Map<String, Object>>(); bands.add(roomRow("Below 0.50", first.stream().filter(l -> l.room.rr() < 0.5).toList())); bands.add(roomRow("0.50 to 1.00", first.stream().filter(l -> l.room.rr() >= 0.5 && l.room.rr() < 1).toList())); bands.add(roomRow("1.00 to 1.30", first.stream().filter(l -> l.room.rr() >= 1).toList()));
        out.put("rows", rows); out.put("bands", bands); out.put("needed", ROOM_NEEDED); out.put("early", (Integer) rows.get(0).get("finished") < ROOM_NEEDED); return out;
    }
    private static Map<String, Object> roomRow(String name, List<Look> l) {
        int target = 0, stop = 0, time = 0, won = 0; double net = 0, rr = 0;
        for (Look x : l) { rr += x.room.rr(); switch (String.valueOf(x.fullOutcome)) { case "Target" -> target++; case "Stop" -> stop++; case "Time" -> time++; default -> { continue; } } net += x.fullNetInr; if (x.fullNetInr > 0) won++; }
        int n = target + stop + time; var m = new LinkedHashMap<String, Object>(); m.put("name", name); m.put("cases", l.size()); m.put("averageRr", l.isEmpty() ? null : rr / l.size()); m.put("finished", n); m.put("target", target); m.put("stop", stop); m.put("time", time); m.put("won", won); m.put("netInr", n == 0 ? null : net); return m;
    }

    public record Snapshot(List<Look> items) {}

    /** A 20-minute move of at least this many normal 1-minute ranges counts as "the index really moved". */
    static final double MOVE_ATR = 1.5;
    static final String KEY = "scalp-looks-v1"; static final int KEEP = 600, KEEP_ROOM = 400;

    private final MarketTickService ticks;
    private final Journal journal;
    private final List<Look> items = new ArrayList<>();

    public SkipTracker(MarketTickService ticks, Journal journal) {
        this.ticks = ticks;
        this.journal = journal;
        try { journal.load(KEY, Snapshot.class).ifPresent(s -> items.addAll(s.items())); } catch (RuntimeException ignored) { }
    }

    private void save() { try { journal.save(KEY, new Snapshot(List.copyOf(items))); } catch (RuntimeException ignored) { } }

    /** Looks from this day on, oldest first. Read only. */
    public synchronized List<Look> since(java.time.LocalDate day) { return items.stream().filter(l -> l.at != null && !com.marketai.audit.Candles.day(l.at).isBefore(day)).toList(); }

    public synchronized void record(Look l) {
        if (l == null || l.at == null) return;
        items.add(l);
        // the refusals with their numbers are rare and needed for weeks, the many waits are not: they make room first
        while (items.stream().filter(x -> x.room == null).count() > KEEP) for (int i = 0; i < items.size(); i++) if (items.get(i).room == null) { items.remove(i); break; }
        while (items.stream().filter(x -> x.room != null).count() > KEEP_ROOM) for (int i = 0; i < items.size(); i++) if (items.get(i).room != null) { items.remove(i); break; }
        save();
    }

    /** Fills the 10- and 20-minute moves from the index price once the time has passed. */
    @Scheduled(scheduler="protection",fixedDelay = 5000)
    public synchronized void update() {
        Instant now = Instant.now();
        boolean changed = false;
        for (Look l : items) {
            if (l.underlyingKey == null || l.at.isBefore(now.minusSeconds(3600))) continue;
            if (l.simKey != null && l.verdict == null) {
                var u = ticks.fresh(l.underlyingKey); var o = ticks.fresh(l.simKey);
                if (step(l, u == null ? 0 : u.ltp().doubleValue(), o == null ? 0 : o.bid().doubleValue(), now)) changed = true;
            }
            if (l.room != null && l.simKey != null && l.fullOutcome == null) {
                var u = ticks.fresh(l.underlyingKey); var o = ticks.fresh(l.simKey);
                if (full(l, u == null ? 0 : u.ltp().doubleValue(), o == null ? 0 : o.bid().doubleValue(), now)) changed = true;
            }
            if (l.move20 != null) continue;
            long mins = java.time.Duration.between(l.at, now).toMinutes();
            if (mins < 10) continue;
            var t = ticks.fresh(l.underlyingKey);
            if (t == null) continue;
            double px = t.ltp().doubleValue();
            // measured close to the 10th and 20th minute or not at all: a late price would answer a different question
            if (l.move10 == null && mins < 12) { l.move10 = px - l.spot; changed = true; }
            if (mins >= 20 && mins < 23) { l.move20 = px - l.spot; changed = true; }
        }
        if (changed) save();
    }

    /** "UP" (a call would have had room), "DOWN" (a put would have), "FLAT", or null when not measured. Pure. */
    public static String direction(Look l) {
        if (l.move20 == null || !(l.atr1 > 0)) return null;
        double thr = MOVE_ATR * l.atr1;
        return l.move20 >= thr ? "UP" : l.move20 <= -thr ? "DOWN" : "FLAT";
    }

    public synchronized Map<String, Object> summary() {
        var byDecision = new TreeMap<String, Integer>();
        var byCode = new TreeMap<String, int[]>();      // total, measured, up, down, flat
        var moveSum = new HashMap<String, Double>();
        int skipTotal = 0, skipMeasured = 0, up = 0, down = 0, flat = 0;
        for (Look l : items) {
            byDecision.merge(l.decision == null ? "?" : l.decision, 1, Integer::sum);
            if (!"SKIP".equals(l.decision)) continue;
            skipTotal++;
            String code = l.code == null || l.code.isBlank() ? "OTHER" : l.code;
            var c = byCode.computeIfAbsent(code, x -> new int[5]);
            c[0]++;
            String dir = direction(l);
            if (dir == null) continue;
            skipMeasured++; c[1]++;
            moveSum.merge(code, l.move20 / l.atr1, Double::sum);
            switch (dir) { case "UP" -> { up++; c[2]++; } case "DOWN" -> { down++; c[3]++; } default -> { flat++; c[4]++; } }
        }
        var codes = new ArrayList<Map<String, Object>>();
        for (var e : byCode.entrySet()) {
            var c = e.getValue();
            var m = new LinkedHashMap<String, Object>();
            m.put("code", e.getKey()); m.put("count", c[0]); m.put("measured", c[1]);
            m.put("indexUp", c[2]); m.put("indexDown", c[3]); m.put("flat", c[4]);
            m.put("avgMove20InAtr", c[1] == 0 ? null : Math.round(moveSum.getOrDefault(e.getKey(), 0.0) / c[1] * 100) / 100.0);
            codes.add(m);
        }
        codes.sort((a, b) -> Integer.compare((int) b.get("count"), (int) a.get("count")));
        var out = new LinkedHashMap<String, Object>();
        out.put("looks", items.size());
        out.put("byDecision", byDecision);
        out.put("skips", skipTotal);
        out.put("skipsMeasured", skipMeasured);
        out.put("skipsIndexUp", up); out.put("skipsIndexDown", down); out.put("skipsFlat", flat);
        out.put("moveThresholdAtr", MOVE_ATR);
        out.put("byCode", codes); out.put("room", roomView(items));
        var verdicts = new TreeMap<String, Integer>(); double saved = 0, missed = 0;
        for (Look l : items) {
            if (l.verdict == null || !"SKIP".equals(l.decision)) continue;
            verdicts.merge(l.verdict, 1, Integer::sum);
            if ("CORRECT".equals(l.verdict)) saved -= l.simNetInr; else if ("MISSED".equals(l.verdict)) missed += l.simNetInr;
        }
        out.put("verdicts", verdicts); out.put("savedInr", saved); out.put("missedInr", missed);
        int from = Math.max(0, items.size() - 40);
        var recent = new ArrayList<Map<String, Object>>();
        for (int i = items.size() - 1; i >= from; i--) {
            var l = items.get(i);
            var m = new LinkedHashMap<String, Object>();
            m.put("at", l.at.toString()); m.put("symbol", l.symbol); m.put("decision", l.decision); m.put("code", l.code); m.put("reason", l.reason);
            m.put("regime", l.regime); m.put("trend5m", l.trend5m); m.put("vwapAtr", l.vwapAtr);
            m.put("failedBreakout", l.failedBreakout); m.put("failedBreakdown", l.failedBreakdown); m.put("minutesLeft", l.minutesLeft);
            m.put("move10", l.move10 == null ? null : Math.round(l.move10 * 10) / 10.0);
            m.put("move20", l.move20 == null ? null : Math.round(l.move20 * 10) / 10.0);
            m.put("afterSkip", direction(l)); m.put("verdict", l.verdict); m.put("lean", l.lean); m.put("simNetInr", l.simOutcome == null ? null : l.simNetInr);
            recent.add(m);
        }
        out.put("recent", recent);
        return out;
    }
}
