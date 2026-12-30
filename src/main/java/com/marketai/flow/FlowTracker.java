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
 * Limits: the feed sends snapshots, not every trade, and it counts only from the moment the app connected. The feed sends the day's running volume, so the first update after a break carries
 * everything that was traded meanwhile: that is kept apart as missed and never counted as buying, selling or activity of that moment. A quiet contract is not a break: other prices still come in.
 * It keeps numbers in memory for today only and never decides a trade.
 */
@Service
public class FlowTracker {
    /** buyPct is null until something was classified. known = share of the WHOLE day's volume whose side is known: low after a late start however good the feed is, so it never decides an entry (see Quality). poc = the price with the most volume seen, or null. */
    public record Stats(double buy, double sell, double unknown, Double buyPct, int samples, double known, Double poc, double seenShare, Instant since, double missed) {
        public double delta() { return buy - sell; }
        /** Enough updates to say something. */
        public boolean usable() { return buyPct != null && samples >= MIN_SAMPLES; }
        /** Volume the app itself saw being traded, with or without a known side. missed = traded while the line was broken: not in here. */
        public double observed() { return buy + sell + unknown; }
    }

    /**
     * How good the estimate is right now, over the last five minutes without a break. classified = share of the volume seen in that time whose side is known; session = the same against the whole
     * day, for information only. ageSeconds = since the last update of any kind, tradeAge = since the last trade whose side is known. buy and sell are the volumes of that window. problem = why it
     * cannot be used yet, or null. recovering = the line broke today and the numbers are being built up again, as opposed to the first start.
     */
    public record Quality(String problem, Double classified, int samples, double volume, double needVolume, long warmSeconds, Long ageSeconds, double session, Long tradeAge, boolean recovering, double buy, double sell, int maxTradeAge) {
        static Quality none(String problem, boolean recovering) { return new Quality(problem, null, 0, 0, 0, 0, null, 0, null, recovering, 0, 0, 0); }
        public boolean ready() { return problem == null; }
        public double warmUp() { return Math.min(1, warmSeconds / (double) WARM_SECONDS); }
        /** Buyers minus sellers in the window, -1 to 1, or null without a known trade. */
        public Double rolling() { return buy + sell > 0 ? (buy - sell) / (buy + sell) : null; }
    }
    static final int WINDOW = 300, WARM_SECONDS = 180, FRESH_SECONDS = 10; static final double MIN_CLASSIFIED = 0.6, MIN_PACE = 0.1;

    /** A break of the line that was long enough to make the running numbers worthless. cut = the connection said so itself; otherwise nothing at all came in, for no instrument. */
    public record Break(Instant from, Instant to, boolean cut) { public long seconds() { return java.time.Duration.between(from, to).getSeconds(); } }
    private int breakSeconds = 10, silentSeconds = 15, contractSeconds = 60, tradeSeconds = 45;
    private final Object lineLock = new Object(); private Instant lastAny, downAt; private volatile Instant blurTo; private volatile Break last; private int breaks;

    /** breakSeconds: a reported disconnection this long starts the numbers again; a shorter one only leaves its volume without a side. silentSeconds: no price of anything. contractSeconds: no price of this one while others move, so its subscription is probably gone. tradeSeconds: how old the last trade with a known side may be. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void limits(@org.springframework.beans.factory.annotation.Value("${flow.feed.break-seconds:10}") int breakSeconds, @org.springframework.beans.factory.annotation.Value("${flow.feed.silent-seconds:15}") int silentSeconds,
                @org.springframework.beans.factory.annotation.Value("${flow.feed.contract-silent-seconds:60}") int contractSeconds, @org.springframework.beans.factory.annotation.Value("${flow.feed.max-trade-age-seconds:45}") int tradeSeconds) {
        this.breakSeconds = Math.max(5, Math.min(60, breakSeconds)); this.silentSeconds = Math.max(5, Math.min(60, silentSeconds)); this.contractSeconds = Math.max(this.silentSeconds, Math.min(300, contractSeconds)); this.tradeSeconds = Math.max(10, Math.min(300, tradeSeconds));
    }
    /** For a line with only a few contracts, where a quarter of a minute without any price is normal: only a minute of silence is a break. */
    public static FlowTracker wide() { var f = new FlowTracker(null); f.limits(60, 60, 60, 300); return f; }
    public void lineDown(Instant at) { synchronized (lineLock) { if (downAt == null) downAt = at; } }
    public boolean isDown() { synchronized (lineLock) { return downAt != null; } }
    /** Other prices came in within the silent limit, so the line works and a contract without updates is simply quiet. */
    public boolean alive(Instant now) { synchronized (lineLock) { return downAt == null && lastAny != null && !lastAny.plusSeconds(silentSeconds).isBefore(now); } }
    /** The first price after a silence ends it. Every price of every instrument passes here. */
    private void heard(Instant t) {
        synchronized (lineLock) {
            if (lastAny != null && t.isBefore(lastAny)) return;
            if (lastAny != null && Candles.day(lastAny).equals(Candles.day(t))) {
                boolean cut = downAt != null; Instant from = cut ? downAt : lastAny; long gone = java.time.Duration.between(from, t).getSeconds();
                if (gone >= (cut ? breakSeconds : silentSeconds)) { last = new Break(from, t, cut); breaks++; } else if (cut) blurTo = t;
            } else { last = null; blurTo = null; breaks = 0; }
            downAt = null; lastAny = t;
        }
    }
    public Map<String, Object> line(Instant now) {
        var b = last; var m = new LinkedHashMap<String, Object>(); m.put("down", isDown()); m.put("alive", alive(now)); m.put("breaks", breaks); m.put("from", b == null ? null : b.from().toString()); m.put("to", b == null ? null : b.to().toString()); m.put("seconds", b == null ? null : b.seconds()); m.put("cut", b == null ? null : b.cut());
        m.put("breakSeconds", breakSeconds); m.put("silentSeconds", silentSeconds); m.put("contractSeconds", contractSeconds); m.put("tradeSeconds", tradeSeconds); return m;
    }

    static final int MIN_SAMPLES = 20, STEP_SECONDS = 1, STEPS = 920;

    private static final class State {
        LocalDate day; long volume; double ltp, bid, ask, buy, sell, unknown, missed; int dir, samples; long away; boolean recovering, lost; Instant at, since, began, tradeAt;
        final Map<Long, double[]> levels = new HashMap<>();
        final ArrayDeque<double[]> steps = new ArrayDeque<>(); // (epoch second, buy so far, sell so far, unknown so far, samples so far); empty after a break
    }
    private final Map<String, State> all = new ConcurrentHashMap<>();

    public FlowTracker(MarketTickService ticks) { if (ticks != null) { ticks.listen(this::onTick); ticks.line().listen((up, at) -> { if (!up) lineDown(at); }); } }

    public void onTick(MarketTick t) {
        if (t == null || t.receivedTime() == null) return; heard(t.receivedTime());
        if (t.ltp() == null || t.ltp().signum() <= 0 || t.volume() <= 0 || t.instrumentKey().contains("_INDEX|")) return; // an index has no traded volume
        var day = Candles.day(t.receivedTime());
        var s = all.computeIfAbsent(t.instrumentKey(), k -> new State());
        synchronized (s) {
            if (s.at != null && t.receivedTime().isBefore(s.at)) return;
            var broke = last; var blur = blurTo; boolean same = s.at != null && day.equals(s.day);
            boolean gap = same && (s.lost || broke != null && s.at.isBefore(broke.to()) || s.at.plusSeconds(contractSeconds).isBefore(t.receivedTime()));
            double ltp = t.ltp().doubleValue(), bid = t.bid() == null ? 0 : t.bid().doubleValue(), ask = t.ask() == null ? 0 : t.ask().doubleValue();
            if (!day.equals(s.day)) { reset(s, day); s.volume = t.volume(); s.began = t.receivedTime(); }
            else {
                long added = t.volume() - s.volume;
                if (added < 0 && !gap) return; // an older update that arrived late
                if (gap) { // start again from this update: what was traded meanwhile belongs to no moment and no side
                    s.steps.clear(); s.recovering = true; s.away += java.time.Duration.between(s.at, t.receivedTime()).getSeconds(); s.missed += Math.max(0, added); s.lost = false; s.volume = t.volume(); s.dir = 0;
                } else if (added > 0) {
                    int dir = blur != null && s.at.isBefore(blur) ? 0 : side(ltp, s.bid, s.ask, s.ltp, s.dir);
                    if (dir > 0) s.buy += added; else if (dir < 0) s.sell += added; else s.unknown += added;
                    if (dir != 0) { s.dir = dir; s.samples++; s.tradeAt = t.receivedTime(); if (s.since == null) s.since = t.receivedTime(); }
                    if (keepsLevels(t.instrumentKey())) s.levels.computeIfAbsent(Math.round(ltp * 100 / step(ltp)), k -> new double[1])[0] += added;
                    s.volume = t.volume();
                }
            }
            s.ltp = ltp; if (bid > 0) s.bid = bid; if (ask > 0) s.ask = ask; s.at = t.receivedTime();
            long sec = t.receivedTime().getEpochSecond();
            if (s.steps.isEmpty() || sec - (long) s.steps.peekLast()[0] >= STEP_SECONDS) { s.steps.addLast(new double[]{sec, s.buy, s.sell, s.unknown, s.samples}); while (s.steps.size() > STEPS) s.steps.removeFirst(); }
        }
    }

    private static void reset(State s, LocalDate day) { s.day = day; s.buy = s.sell = s.unknown = s.missed = s.ltp = s.bid = s.ask = 0; s.dir = s.samples = 0; s.away = 0; s.recovering = s.lost = false; s.at = s.since = s.began = s.tradeAt = null; s.levels.clear(); s.steps.clear(); }
    /** Price levels are kept for shares and for futures; thousands of option prices would only cost memory. */
    private boolean keepsLevels(String key) { return key.contains("_EQ|") || futures.contains(key); }
    private volatile Set<String> futures = Set.of();
    public void futures(Collection<String> keys) { futures = Set.copyOf(keys); }
    /** One level is about 0.05% of the price, in paise. */
    static double step(double price) { return Math.max(5, Math.pow(10, Math.floor(Math.log10(price * 100 * 0.0005)))); }

    /** +1 a buyer was in a hurry, -1 a seller, 0 unknown. bid and ask are the quote BEFORE this trade. Pure. */
    public static int side(double ltp, double bid, double ask, double lastPrice, int lastDir) {
        if (ask > 0 && ltp >= ask) return 1;
        if (bid > 0 && ltp <= bid) return -1;
        if (bid > 0 && ask > bid) { double mid = (bid + ask) / 2; if (ltp > mid) return 1; if (ltp < mid) return -1; }
        return lastPrice <= 0 ? 0 : ltp > lastPrice ? 1 : ltp < lastPrice ? -1 : lastDir;
    }

    /** A look takes a moment and prices keep coming in meanwhile. Data that arrived after the look began is newer, not wrong: the look then counts from that moment (at most ten seconds, anything beyond is a wrong clock). */
    static Instant newest(Instant now, Instant... seen) { var n = now; for (var s : seen) if (s != null && s.isAfter(n) && !s.isAfter(now.plusSeconds(10))) n = s; return n; }
    Instant lastAt(String key) { var s = key == null ? null : all.get(key); if (s == null) return null; synchronized (s) { return s.at; } }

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
            return new Stats(s.buy, s.sell, s.unknown, known > 0 ? s.buy / known * 100 : null, s.samples, s.volume > 0 ? known / s.volume : 0, poc, s.volume > 0 ? seen / s.volume : 0, s.since, s.missed);
        }
    }

    /** Never null. Asked again right before an entry, so it always describes this moment. */
    public Quality quality(String key, Instant asked) { return quality(key, asked, tradeSeconds); }
    public int tradeLimit() { return tradeSeconds; }
    /** The settings in words, for the name of the set of settings. */
    public String settings() { return "break " + breakSeconds + ", silent " + silentSeconds + ", contract " + contractSeconds + ", trade age " + tradeSeconds + ", window " + WINDOW + ", warm-up " + WARM_SECONDS + ", trades " + MIN_SAMPLES + ", side known " + MIN_CLASSIFIED + ", pace " + MIN_PACE; }
    /** The stream of this contract was lost although the line stands: what its next update adds belongs to no moment, as after any break. */
    public void contractLost(String key) { var s = key == null ? null : all.get(key); if (s != null) synchronized (s) { s.lost = true; } }
    Quality quality(String key, Instant asked, int tradeSeconds) {
        Instant now = newest(asked, lastAt(key));
        var s = key == null ? null : all.get(key); if (s == null) return Quality.none(isDown() ? "LINE_DOWN" : "NO_FEED", false);
        synchronized (s) {
            if (s.at == null || !Candles.day(now).equals(s.day)) return Quality.none(isDown() ? "LINE_DOWN" : "NO_FEED", false);
            var broke = last; boolean behind = s.lost || broke != null && s.at.isBefore(broke.to()); // the line is back, this contract has not been heard since
            var first = behind ? null : s.steps.peekFirst(); double[] ref = first; if (first != null) for (var x : s.steps) { if (now.getEpochSecond() - x[0] < WINDOW) break; ref = x; }
            long age = java.time.Duration.between(s.at, now).getSeconds(), warm = first == null ? 0 : Math.max(0, now.getEpochSecond() - (long) first[0]); Long trade = s.tradeAt == null ? null : Math.max(0, java.time.Duration.between(s.tradeAt, now).getSeconds());
            double b = ref == null ? 0 : s.buy - ref[1], q = ref == null ? 0 : s.sell - ref[2], all = ref == null ? 0 : b + q + s.unknown - ref[3]; int samples = ref == null ? 0 : s.samples - (int) ref[4]; long span = Math.min(WINDOW, warm);
            double lived = Math.max(1, java.time.Duration.between(s.began, now).getSeconds() - s.away), need = MIN_PACE * (s.buy + s.sell + s.unknown) / lived * span; Double part = all > 0 ? (b + q) / all : null;
            String no = isDown() ? "LINE_DOWN" : behind ? "RECOVERING" : age < 0 || age > FRESH_SECONDS ? alive(now) ? "QUIET_FEED" : "STALE_FEED" : warm < WARM_SECONDS ? s.recovering ? "RECOVERING" : "WARMING_UP" : !(all > 0) || all < need ? "LOW_RECENT_VOLUME"
                    : samples < MIN_SAMPLES ? "FEW_SAMPLES" : trade == null || trade > tradeSeconds ? "STALE_TRADES" : part < MIN_CLASSIFIED ? "LOW_CLASSIFICATION" : null;
            if (no == null) s.recovering = false;
            return new Quality(no, part, samples, all, need, warm, Math.max(0, age), s.volume > 0 ? (s.buy + s.sell) / s.volume : 0, trade, s.recovering || behind, b, q, tradeSeconds);
        }
    }

    /** Buyers minus sellers over the last minutes as a share of the known volume (-1 to 1), or null without enough of it. */
    public Double recent(String key, int minutes, Instant now) {
        return recentSeconds(key, minutes * 60, now);
    }

    public Double recentSeconds(String key, int seconds, Instant asked) {
        Instant now = newest(asked, lastAt(key));
        if (seconds < 1 || seconds > 900 || !fresh(key, now, 10)) return null;
        var s = all.get(key);
        synchronized (s) {
            if (!Candles.day(now).equals(s.day)) return null;
            var broke = last; if (s.lost || broke != null && s.at.isBefore(broke.to()) || isDown()) return null;
            // the totals stand still between two updates, so the last one before the window holds at its start; a break empties the list, so this never reaches over a break
            double[] ref = null; for (var x : s.steps) { if (now.getEpochSecond() - x[0] < seconds) break; ref = x; }
            if (ref == null) return null;
            double b = s.buy - ref[1], q = s.sell - ref[2];
            return b + q > 0 ? (b - q) / (b + q) : null;
        }
    }
}
