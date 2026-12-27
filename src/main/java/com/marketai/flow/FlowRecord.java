package com.marketai.flow;

import com.marketai.audit.Candles;
import com.marketai.domain.MarketTick;
import com.marketai.market.MarketTickService;
import com.marketai.phase4.Journal;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;

/**
 * Did the order-flow stock ideas work? Each one is followed on the stock's own price until its stop, its target or 15:15, and costs are taken off. It is a record of its own:
 * not a paper trade, not counted on any scoreboard, never an order. If the stock's price does not beat the costs, an option on it will not either.
 */
@Service
public class FlowRecord {
    public static final class Item {
        public String key, symbol, day, outcome; public boolean buy; public double entry, stop, target; public int agree, strength, quality; public Instant at, closed; public Double netPct, netR;
    }
    public static final class Items { public List<Item> items = new ArrayList<>(); }

    static final String STATE = "flow-ideas-v1";
    static final double COST_PCT = 0.05; // buying and selling a share within the day: charges and the price gap
    static final int KEEP = 1000, LAST = 15 * 60 + 15, NEEDED = 50, A_DAY = 2;

    private final Journal journal; private final MarketTickService ticks; private final List<Item> items = new ArrayList<>();

    public FlowRecord(Journal journal, MarketTickService ticks) {
        this.journal = journal; this.ticks = ticks;
        try { journal.load(STATE, Items.class).ifPresent(x -> items.addAll(x.items)); } catch (RuntimeException ignored) { }
    }

    /** One open idea per stock, at most two a day per stock and side. */
    public synchronized void add(List<FlowBoard.Idea> ideas, Instant now) {
        String day = Candles.day(now).toString(); boolean changed = false;
        for (var i : ideas) {
            if (items.stream().anyMatch(x -> x.key.equals(i.key()) && x.outcome == null) || items.stream().filter(x -> x.key.equals(i.key()) && x.buy == i.buy() && day.equals(x.day)).count() >= A_DAY) continue;
            var x = new Item(); x.key = i.key(); x.symbol = i.symbol(); x.day = day; x.buy = i.buy(); x.entry = i.price(); x.stop = i.stop(); x.target = i.target(); x.agree = i.agree(); x.strength = i.strength(); x.quality = i.quality(); x.at = now;
            items.add(x); changed = true;
        }
        if (changed) save();
    }

    @Scheduled(scheduler = "agents", initialDelay = 95_000, fixedDelay = 5_000)
    public void follow() { follow(Instant.now()); }

    synchronized void follow(Instant now) {
        boolean changed = false; String day = Candles.day(now).toString();
        for (var x : items) {
            if (x.outcome != null) continue;
            if (!day.equals(x.day)) { x.outcome = "UNKNOWN"; x.closed = now; changed = true; continue; } // the app was off at the close: no result rather than a guess
            MarketTick t = ticks.latest(x.key);
            if (t == null || t.ltp().signum() <= 0 || t.receivedTime().plusSeconds(120).isBefore(now)) continue;
            changed |= step(x, t.ltp().doubleValue(), now);
        }
        if (changed) save();
    }

    /** Closes the idea when this price ends it. A stop is booked at the price seen, also when that is worse than the stop; a target at the target. */
    static boolean step(Item x, double price, Instant now) {
        int s = x.buy ? 1 : -1; boolean stop = s * (price - x.stop) <= 0, target = s * (price - x.target) >= 0, time = Candles.minuteOfDay(now) >= LAST;
        if (!stop && !target && !time) return false;
        double exit = target ? x.target : price;
        x.outcome = stop ? "STOP" : target ? "TARGET" : "TIME"; x.closed = now;
        x.netPct = s * (exit / x.entry - 1) * 100 - COST_PCT; x.netR = x.netPct / (Math.abs(x.entry - x.stop) / x.entry * 100);
        return true;
    }

    private void save() {
        while (items.size() > KEEP) items.remove(0);
        try { var s = new Items(); s.items = new ArrayList<>(items); journal.save(STATE, s); } catch (RuntimeException ignored) { }
    }

    public synchronized Map<String, Object> summary() {
        var done = items.stream().filter(x -> x.netPct != null).toList(); var m = new LinkedHashMap<String, Object>();
        m.put("finished", done.size()); m.put("open", items.stream().filter(x -> x.outcome == null).count()); m.put("needed", NEEDED);
        m.put("won", done.stream().filter(x -> x.netPct > 0).count());
        m.put("averagePct", done.isEmpty() ? null : done.stream().mapToDouble(x -> x.netPct).average().orElse(0)); m.put("averageR", done.isEmpty() ? null : done.stream().mapToDouble(x -> x.netR).average().orElse(0));
        var recent = new ArrayList<>(items.subList(Math.max(0, items.size() - 10), items.size())); Collections.reverse(recent); m.put("recent", recent);
        return m;
    }
}
