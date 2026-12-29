package com.marketai.flow;

import com.marketai.audit.Candles;
import com.marketai.domain.MarketTick;
import com.marketai.market.MarketTickService;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Estimates who was in a hurry, buyers or sellers, for every instrument the app already streams. The volume added between two updates is given to the buyers when the
 * trade was at or above the ask that stood before it, to the sellers at or below the bid, otherwise by which side of the middle it was, and last by whether price rose or fell.
 * Limits: the feed sends snapshots, not every trade, and it counts only from the moment the app connected. Volume after a gap of a minute has no known side.
 * It keeps numbers in memory for today only and never decides a trade.
 */
@Service
public class FlowTracker {
    /** buyPct is null until something was classified. known = share of the day's volume whose side is known. poc = the price with the most volume seen, or null. */
    public record Stats(double buy, double sell, double unknown, Double buyPct, int samples, double known, Double poc, double seenShare, Instant since) {
        public double delta() { return buy - sell; }
        /** Enough updates to say something. */
        public boolean usable() { return buyPct != null && samples >= MIN_SAMPLES; }
    }

    static final int MIN_SAMPLES = 20, GAP_SECONDS = 60, STEP_SECONDS = 1, STEPS = 920;

    private static final class State {
        LocalDate day; long volume; double ltp, bid, ask, buy, sell, unknown; int dir, samples; Instant at, since;
        final Map<Long, double[]> levels = new HashMap<>();
        final ArrayDeque<double[]> steps = new ArrayDeque<>(); // (epoch second, buy so far, sell so far)
    }
    private final Map<String, State> all = new ConcurrentHashMap<>();

    public FlowTracker(MarketTickService ticks) { if (ticks != null) ticks.listen(this::onTick); }

    public void onTick(MarketTick t) {
        if (t == null || t.ltp() == null || t.ltp().signum() <= 0 || t.volume() <= 0 || t.instrumentKey().contains("_INDEX|")) return; // an index has no traded volume
        var day = Candles.day(t.receivedTime());
        var s = all.computeIfAbsent(t.instrumentKey(), k -> new State());
        synchronized (s) {
            if (s.at != null && t.receivedTime().isBefore(s.at)) return;
            if (s.at != null && s.at.plusSeconds(GAP_SECONDS).isBefore(t.receivedTime())) s.steps.clear();
            double ltp = t.ltp().doubleValue(), bid = t.bid() == null ? 0 : t.bid().doubleValue(), ask = t.ask() == null ? 0 : t.ask().doubleValue();
            if (!day.equals(s.day)) { reset(s, day); s.volume = t.volume(); }
            else {
                long added = t.volume() - s.volume;
                if (added < 0) return; // an older update that arrived late
                if (added > 0) {
                    boolean gap = s.at != null && s.at.plusSeconds(GAP_SECONDS).isBefore(t.receivedTime());
                    if (gap) s.steps.clear();
                    int dir = gap ? 0 : side(ltp, s.bid, s.ask, s.ltp, s.dir);
                    if (dir > 0) s.buy += added; else if (dir < 0) s.sell += added; else s.unknown += added;
                    if (dir != 0) { s.dir = dir; s.samples++; if (s.since == null) s.since = t.receivedTime(); }
                    if (keepsLevels(t.instrumentKey())) s.levels.computeIfAbsent(Math.round(ltp * 100 / step(ltp)), k -> new double[1])[0] += added;
                    s.volume = t.volume();
                }
            }
            s.ltp = ltp; if (bid > 0) s.bid = bid; if (ask > 0) s.ask = ask; s.at = t.receivedTime();
            long sec = t.receivedTime().getEpochSecond();
            if (s.steps.isEmpty() || sec - (long) s.steps.peekLast()[0] >= STEP_SECONDS) { s.steps.addLast(new double[]{sec, s.buy, s.sell}); while (s.steps.size() > STEPS) s.steps.removeFirst(); }
        }
    }

    private static void reset(State s, LocalDate day) { s.day = day; s.buy = s.sell = s.unknown = s.ltp = s.bid = s.ask = 0; s.dir = s.samples = 0; s.at = s.since = null; s.levels.clear(); s.steps.clear(); }
    /** Price levels are kept for shares and for futures; thousands of option prices would only cost memory. */
    private boolean keepsLevels(String key) { return key.contains("_EQ|") || futures.contains(key); }
    private volatile Set<String> futures = Set.of();
    public void futures(Collection<String> keys) { futures = Set.copyOf(keys); }
    /** One level is about 0.05% of the price, in paise. */
    static double step(double price) { return Math.max(5, Math.pow(10, Math.floor(Math.log10(price * 100 * 0.0005)))); }

    /** +1 a buyer was in a hurry, -1 a seller, 0 unknown. bid and ask are the quote BEFORE this trade. Pure. */
    static int side(double ltp, double bid, double ask, double lastPrice, int lastDir) {
        if (ask > 0 && ltp >= ask) return 1;
        if (bid > 0 && ltp <= bid) return -1;
        if (bid > 0 && ask > bid) { double mid = (bid + ask) / 2; if (ltp > mid) return 1; if (ltp < mid) return -1; }
        return lastPrice <= 0 ? 0 : ltp > lastPrice ? 1 : ltp < lastPrice ? -1 : lastDir;
    }

    /** Freshness of the classified feed, separate from the market quote. */
    public boolean fresh(String key, Instant now, long seconds) {
        var s = key == null ? null : all.get(key);
        if (s == null) return false;
        synchronized (s) { return s.at != null && !s.at.isAfter(now) && !s.at.plusSeconds(seconds).isBefore(now) && Candles.day(now).equals(s.day); }
    }

    public Stats stats(String key, Instant now) {
        var s = key == null ? null : all.get(key);
        if (s == null) return null;
        synchronized (s) {
            if (!Candles.day(now).equals(s.day)) return null;
            double known = s.buy + s.sell, seen = known + s.unknown, top = 0; Double poc = null;
            for (var e : s.levels.entrySet()) if (e.getValue()[0] > top) { top = e.getValue()[0]; poc = e.getKey() * step(s.ltp) / 100; }
            return new Stats(s.buy, s.sell, s.unknown, known > 0 ? s.buy / known * 100 : null, s.samples, s.volume > 0 ? known / s.volume : 0, poc, s.volume > 0 ? seen / s.volume : 0, s.since);
        }
    }

    /** Buyers minus sellers over the last minutes as a share of the known volume (-1 to 1), or null without enough of it. */
    public Double recent(String key, int minutes, Instant now) {
        return recentSeconds(key, minutes * 60, now);
    }

    public Double recentSeconds(String key, int seconds, Instant now) {
        if (seconds < 1 || seconds > 900 || !fresh(key, now, 10)) return null;
        var s = all.get(key);
        synchronized (s) {
            if (!Candles.day(now).equals(s.day)) return null;
            double[] ref = null; for (var x : s.steps) { double age = now.getEpochSecond() - x[0]; if (age <= seconds + 5L && age >= seconds) { ref = x; break; } }
            if (ref == null) return null;
            double b = s.buy - ref[1], q = s.sell - ref[2];
            return b + q > 0 ? (b - q) / (b + q) : null;
        }
    }
}
