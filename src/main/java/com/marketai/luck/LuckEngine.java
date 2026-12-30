package com.marketai.luck;

import com.marketai.audit.Candles;
import com.marketai.audit.CostModel;
import com.marketai.domain.MarketTick;
import com.marketai.market.Ladder;

import java.time.*;
import java.util.*;

/**
 * The paper scalper "Luck": for each index a machine with five states, fed one price update after another by one single thread. BLOCKED: no look now, for a reason that is written down. FLAT: it looks
 * at every update of the future. PENDING_ENTRY: a pretended limit order waits for a price that came in after it. IN_POSITION: stop, target, turn of the order flow and time are watched together.
 * EXITING: a pretended protected sale. It knows no broker and no order interface, so nothing here can ever become a real order. Time only comes in from outside, so a day can be replayed exactly.
 */
public final class LuckEngine {
    public enum Phase { BLOCKED, FLAT, PENDING_ENTRY, IN_POSITION, EXITING }
    /** ok null = not known; that is a no as well. */
    public record Check(String name, Boolean ok, String text) { boolean passed() { return Boolean.TRUE.equals(ok); } }
    public record Contract(String key, boolean call, double strike, int lot, double tick, String expiry) { }
    /** What belongs together: the index, its near future and the options near the price. */
    public record Plan(String index, String symbol, String future, List<Contract> options) { public Plan { options = List.copyOf(options); } }
    /** The straddle is the call and the put at the strike nearest to the index. risePct: its change in a minute; callOi and putOi: change of open positions in three minutes, percent of both together. */
    public record Straddle(double strike, double now, Double average, Double risePct, Double callOi, Double putOi) { }

    static final class Quote {
        double bid, ask, last, average, delta; long oi; Ladder ladder; Instant at; final ArrayDeque<double[]> past = new ArrayDeque<>(); // second, middle, open interest
        double mid() { return (bid + ask) / 2; } boolean good() { return bid > 0 && ask >= bid; }
        void on(MarketTick t, Ladder l, double atp, Instant now) {
            bid = t.bid() == null ? 0 : t.bid().doubleValue(); ask = t.ask() == null ? 0 : t.ask().doubleValue(); last = t.ltp() == null ? 0 : t.ltp().doubleValue(); if (t.delta() != null && t.delta().signum() != 0) delta = t.delta().doubleValue(); oi = t.openInterest(); ladder = l; if (atp > 0) average = atp; at = now;
            if (good() && (past.isEmpty() || now.getEpochSecond() > (long) past.peekLast()[0])) { past.addLast(new double[]{now.getEpochSecond(), mid(), oi}); while (now.getEpochSecond() - past.peekFirst()[0] > 200) past.removeFirst(); }
        }
        /** The last known values at least that many seconds ago, or null when it was not watched that long. */
        double[] ago(long now, int seconds) { double[] r = null; for (var p : past) { if (now - p[0] < seconds) break; r = p; } return r; }
    }
    static final class Order { String id; Contract c; double limit, signalAsk, trigger; int qty, tries; Instant placed; String why; LuckSignal signal; List<Check> checks = List.of(); double expected, breakeven, stopPts, future; String market; }
    private record Mark(Instant due, java.util.function.Consumer<Double> to, String key, double from, boolean mid) { }

    final class Machine {
        Plan plan; final LuckFlow flow = new LuckFlow(); final ArrayDeque<double[]> spot = new ArrayDeque<>(); Instant spotAt, pauseTo, leaning; String pauseWhy, why = "Waiting for the first price"; Phase phase = Phase.BLOCKED;
        LuckFlow.Read read; Straddle straddle; List<Check> checks = List.of(); int side, taken; Order order; LuckTrade trade; LuckSignal signal; Instant exitSince; double impulse = Double.NaN;
        Machine(Plan p) { plan = p; }
    }

    final LuckConfig k; private final Map<String, Machine> machines = new LinkedHashMap<>(); private final Map<String, Machine> byKey = new HashMap<>(); private final Map<String, Quote> quotes = new HashMap<>();
    final List<LuckTrade> trades = new ArrayList<>(); final List<LuckSignal> signals = new ArrayList<>(); private final List<Mark> marks = new ArrayList<>(); private final Set<String> ids = new HashSet<>();
    private LocalDate day; double dayNet; boolean killed, off; String killedWhy; private double tokens; private Instant filled; private volatile boolean lineDown; int resets; boolean dirty;
    private final java.util.function.BiConsumer<String, String> tell; java.util.function.Function<String, String> eventToday = s -> null;

    public LuckEngine(LuckConfig k, java.util.function.BiConsumer<String, String> tell) { this.k = k; this.tell = tell; tokens = k.ordersPerSecond; }

    /* ---------- what is watched ---------- */
    void plans(List<Plan> plans) {
        byKey.clear(); for (var p : plans) { var m = machines.computeIfAbsent(p.index(), x -> new Machine(p)); if (!Objects.equals(m.plan.future(), p.future())) m.flow.reset(); m.plan = p; byKey.put(p.index(), m); byKey.put(p.future(), m); for (var c : p.options()) byKey.put(c.key(), m); if (m.trade != null) byKey.put(m.trade.option, m); if (m.order != null) byKey.put(m.order.c.key(), m); }
        quotes.keySet().retainAll(byKey.keySet());
    }
    Collection<Machine> machines() { return machines.values(); }
    Quote quote(String key) { return quotes.get(key); }

    /** What was saved before a restart. A trade that was still open is sold at the first usable price, before anything new is bought; one from another day can no longer be priced and does not count. */
    void restore(List<LuckTrade> old, List<LuckSignal> looks, Instant now) {
        trades.addAll(old); signals.addAll(looks); day = Candles.day(now);
        for (var t : trades) { if (t.id != null) ids.add(t.id); if (t.counted() && Candles.day(t.closedAt).equals(day)) dayNet += t.netInr; if (!t.open()) continue; if (Candles.day(t.openedAt).equals(day) && Candles.isSession(now)) waiting.add(t); else unsure(t, now, "The app was not running when it had to be sold"); }
    }
    private final List<LuckTrade> waiting = new ArrayList<>();
    private void adopt(Machine m, Instant now) { var it = waiting.iterator(); while (it.hasNext()) { var t = it.next(); if (!m.plan.index().equals(t.underlying) || m.trade != null) continue; it.remove(); m.trade = t; byKey.put(t.option, m); exit(m, "The app was started again", now); } }

    /* ---------- one update ---------- */
    /** Prices count from the moment they arrived (got), so waiting in our own queue makes them older too. */
    void on(MarketTick t, Ladder l, double average, Instant now) {
        var m = byKey.get(t.instrumentKey()); if (m == null) return; Instant got = t.receivedTime() == null || t.receivedTime().isAfter(now) ? now : t.receivedTime(); roll(now); if (lineDown) { lineDown = false; machines.values().forEach(x -> { x.flow.reset(); x.spot.clear(); }); resets++; }
        if (t.instrumentKey().equals(m.plan.index())) {
            double px = t.ltp() == null ? 0 : t.ltp().doubleValue(); if (!(px > 0)) return; m.spotAt = got; long s = got.getEpochSecond(); if (m.spot.isEmpty() || (long) m.spot.peekLast()[0] != s) m.spot.addLast(new double[]{s, px}); else m.spot.peekLast()[1] = px; while (s - m.spot.peekFirst()[0] > 60) m.spot.removeFirst(); return;
        }
        if (t.instrumentKey().equals(m.plan.future())) {
            if (m.flow.at() != null && Duration.between(m.flow.at(), now).toSeconds() > k.gapSeconds) { m.flow.reset(); resets++; } m.flow.on(t, l, got); m.read = m.flow.read(now, k.warmSeconds); if (m.phase == Phase.FLAT || m.phase == Phase.BLOCKED) look(m, now); else watch(m, now); return;
        }
        quotes.computeIfAbsent(t.instrumentKey(), x -> new Quote()).on(t, l, average, got); due(now); watch(m, now);
    }
    /** Time passes also without prices: orders run out, trades reach their time limit. */
    void clock(Instant now) { roll(now); due(now); for (var m : machines.values()) { adopt(m, now); if (m.phase == Phase.BLOCKED || m.phase == Phase.FLAT) { var no = blocked(m, now); if (no != null) block(m, no); else if (m.phase == Phase.BLOCKED) { m.phase = Phase.FLAT; m.why = "Looking at every price update"; } } else watch(m, now); } }
    void lineDown() { lineDown = true; }
    private void roll(Instant now) { var d = Candles.day(now); if (d.equals(day)) return; day = d; dayNet = 0; killed = false; killedWhy = null; ids.clear(); for (var m : machines.values()) { m.taken = 0; m.pauseTo = null; m.flow.reset(); m.spot.clear(); m.signal = null; } }

    /* ---------- FLAT: is there a trade? ---------- */
    String blocked(Machine m, Instant now) {
        int minute = Candles.minuteOfDay(now); if (!k.enabled) return "Luck is switched off in the settings"; if (!Candles.isSession(now)) return "The market is closed"; if (minute < k.from) return "New trades start at " + LuckConfig.hm(k.from); if (minute >= k.lastEntry) return "No new trades after " + LuckConfig.hm(k.lastEntry);
        if (off) return "You stopped new trades"; if (killed) return killedWhy; var b = k.blackout(now); if (b != null) return "No trades around important news (" + b + ")"; var e = eventToday.apply(m.plan.symbol()); if (e != null) return e;
        if (m.taken >= k.tradesPerIndex) return "The " + k.tradesPerIndex + " trades of today are used up"; if (m.pauseTo != null && now.isBefore(m.pauseTo)) return m.pauseWhy + ", " + Math.max(1, Duration.between(now, m.pauseTo).toSeconds()) + " seconds left";
        if (lineDown) return "The price line is broken"; if (m.flow.at() == null || Duration.between(m.flow.at(), now).toSeconds() > k.gapSeconds) return "No fresh price of the future"; var r = m.flow.read(now, k.warmSeconds); m.read = r; return r.problem();
    }
    private void block(Machine m, String why) { m.phase = Phase.BLOCKED; m.why = why; m.checks = List.of(); m.side = 0; m.leaning = null; }

    private void look(Machine m, Instant now) {
        var no = blocked(m, now); if (no != null) { block(m, no); return; } m.phase = Phase.FLAT; var r = m.read; m.impulse = impulse(m, now); m.straddle = straddle(m, now);
        int side = trigger(r, m.impulse); if (side == 0) { m.side = 0; m.leaning = null; m.why = leaning(r, m.impulse); m.checks = List.of(); return; }
        if (side != m.side) { m.side = side; m.leaning = now; } if (Duration.between(m.leaning, now).toMillis() < k.confirmMs) { m.why = "A signal to buy a " + (side > 0 ? "call" : "put") + " has just appeared; it must hold for a moment"; return; }
        var c = option(m, side > 0); var q = c == null ? null : quotes.get(c.key()); var list = new ArrayList<Check>(); var o = gates(m, side, c, q, list, now); m.checks = List.copyOf(list);
        var bad = list.stream().filter(x -> !x.passed()).findFirst().orElse(null); note(m, side, c, q, o, list, bad, now);
        if (bad != null) { m.why = "Signal to buy a " + (side > 0 ? "call" : "put") + ", left out: " + bad.name().toLowerCase(Locale.ROOT) + ". " + bad.text(); return; }
        if (!order(1, true, now)) { m.why = "Too many orders in this second"; return; }
        if (!ids.add(o.id)) return; o.signal = m.signal; m.signal.result = "ORDERED"; o.placed = now; m.order = o; m.phase = Phase.PENDING_ENTRY; m.why = "Waiting to buy " + name(m, c) + " at " + o.limit + " or lower"; dirty = true;
    }

    /** All four must point the same way: waiting orders, order flow, traded volume, and the index itself. 1 = up, -1 = down, 0 = no signal. */
    int trigger(LuckFlow.Read r, double impulse) {
        if (r.obi() > k.minObi && r.ofi() > k.minOfi && r.cvdZ() > k.minCvdZ && impulse > 0) return 1; return r.obi() < -k.minObi && r.ofi() < -k.minOfi && r.cvdZ() < -k.minCvdZ && impulse < 0 ? -1 : 0;
    }
    private String leaning(LuckFlow.Read r, double impulse) {
        int up = (r.obi() > k.minObi ? 1 : 0) + (r.ofi() > k.minOfi ? 1 : 0) + (r.cvdZ() > k.minCvdZ ? 1 : 0) + (impulse > 0 ? 1 : 0), down = (r.obi() < -k.minObi ? 1 : 0) + (r.ofi() < -k.minOfi ? 1 : 0) + (r.cvdZ() < -k.minCvdZ ? 1 : 0) + (impulse < 0 ? 1 : 0);
        return "No signal: " + Math.max(up, down) + " of 4 signs point " + (up >= down ? "up" : "down") + ", all 4 are needed";
    }
    /** The index's own move over ten seconds, in points. */
    private double impulse(Machine m, Instant now) { if (m.spot.isEmpty() || m.spotAt == null || Duration.between(m.spotAt, now).toMillis() > k.maxSpotMs) return Double.NaN; double[] r = null; for (var p : m.spot) { if (now.getEpochSecond() - p[0] < 10) break; r = p; } return r == null ? Double.NaN : m.spot.peekLast()[1] - r[1]; }
    private Contract option(Machine m, boolean call) { if (m.spot.isEmpty()) return null; double s = m.spot.peekLast()[1]; return m.plan.options().stream().filter(c -> c.call() == call).min(Comparator.comparingDouble(c -> Math.abs(c.strike() - s))).orElse(null); }

    Straddle straddle(Machine m, Instant now) {
        var c = option(m, true); if (c == null) return null; var p = m.plan.options().stream().filter(x -> !x.call() && x.strike() == c.strike()).findFirst().orElse(null); if (p == null) return null; var a = quotes.get(c.key()); var b = quotes.get(p.key()); if (a == null || b == null || !a.good() || !b.good()) return null;
        long s = now.getEpochSecond(); double both = a.mid() + b.mid(); var a1 = a.ago(s, 60); var b1 = b.ago(s, 60); Double rise = a1 == null || b1 == null ? null : (both / (a1[1] + b1[1]) - 1) * 100, dc = null, dp = null; var a3 = a.ago(s, 180); var b3 = b.ago(s, 180);
        if (a3 != null && b3 != null && a3[2] > 0 && b3[2] > 0 && a.oi > 0 && b.oi > 0) { double all = a3[2] + b3[2]; dc = (a.oi - a3[2]) / all * 100; dp = (b.oi - b3[2]) / all * 100; } return new Straddle(c.strike(), both, a.average > 0 && b.average > 0 ? a.average + b.average : null, rise, dc, dp);
    }

    /** Everything that must be right besides the signal. Returns the order that would be placed, or null when there is no option to buy. */
    private Order gates(Machine m, int side, Contract c, Quote q, List<Check> out, Instant now) {
        var r = m.read; long bookMs = Duration.between(r.at(), now).toMillis(); Long optMs = q == null || q.at == null ? null : Duration.between(q.at, now).toMillis();
        boolean fresh = bookMs <= k.maxBookMs && optMs != null && optMs <= k.maxOptionMs && q.good(); out.add(new Check("Fresh prices", fresh, "Future " + bookMs + " ms old (limit " + k.maxBookMs + "), option " + (optMs == null ? "without a price" : optMs + " ms old (limit " + k.maxOptionMs + ")")));
        double fs = r.spread() / r.range(), pace = r.paceRatio(); out.add(new Check("Gap of the future", fs <= k.maxFutureSpread, f("%.2f points, %.2f of a normal minute (limit %.2f)", r.spread(), fs, k.maxFutureSpread)));
        out.add(new Check("Pace of trading", Double.isNaN(pace) ? null : pace >= k.minPace && pace <= k.maxPace, Double.isNaN(pace) ? "Not known yet" : f("%.1f times the usual (%.1f to %.0f is normal)", pace, k.minPace, k.maxPace)));
        if (c == null || q == null || !q.good()) { out.add(new Check("Option", false, "No option near the price has a usable bid and ask")); return null; }
        double os = (q.ask - q.bid) / q.mid() * 100; out.add(new Check("Gap of the option", os <= k.maxOptionSpreadPct, f("%.2f%% (limit %.1f%%)", os, k.maxOptionSpreadPct)));
        var s = m.straddle; boolean above = s != null && s.average() != null && s.now() >= s.average(), rising = s != null && s.risePct() != null && s.risePct() >= k.minStraddleRisePct;
        out.add(new Check("Straddle", s == null || s.average() == null && s.risePct() == null ? null : above || rising, s == null ? "Call and put at the price are not both known" : f("Call and put together %.1f", s.now()) + (s.average() == null ? "" : f(", day's average %.1f", s.average())) + (s.risePct() == null ? "" : f(", %+.2f%% in a minute", s.risePct())) + (above || rising ? "" : ". It must be above its average or rising")));
        Double against = s == null || s.callOi() == null ? null : side > 0 ? s.callOi() - s.putOi() : s.putOi() - s.callOi();
        out.add(new Check("Open positions", against == null ? null : against <= k.maxOiAgainstPct, against == null ? "Not known yet: needs three minutes at this strike" : f("%+.2f%% more new positions against the trade in three minutes (limit %.1f%%)", against, k.maxOiAgainstPct)));

        double delta = Math.abs(q.delta) >= 0.2 && Math.abs(q.delta) <= 0.9 ? Math.abs(q.delta) : 0.5; var o = new Order(); o.c = c; o.qty = c.lot(); o.signalAsk = q.ask; o.future = r.price(); o.market = r.trend() >= 0.35 ? "Trend" : "Choppy";
        double strength = (Math.min(1, Math.abs(r.obi()) / 0.6) + Math.min(1, Math.abs(r.ofi()) / 3) + Math.min(1, Math.abs(r.cvdZ()) / 3) + Math.max(0, Math.min(1, r.tilt() * side))) / 4;
        o.expected = delta * k.moveFactor * strength * r.range() * Math.sqrt(k.holdSeconds / 60.0); o.breakeven = breakeven(c, q);
        out.add(new Check("Pays for its costs", o.expected >= k.edge * o.breakeven, f("Expected move %.2f points, costs %.2f; needs %.1f times the costs", o.expected, o.breakeven, k.edge)));
        o.stopPts = Math.max(Math.max(k.stopRanges * r.range() * delta, 3 * (q.ask - q.bid)), 4 * c.tick()); double money = q.ask * c.lot(), risk = o.stopPts * c.lot() + CostModel.forKey(c.key()).roundTrip(q.ask, Math.max(c.tick(), q.ask - o.stopPts), c.lot());
        out.add(new Check("Money for one lot", money <= k.capital && risk <= k.risk, f("Costs ₹%,.0f (limit ₹%,.0f), may lose ₹%,.0f (limit ₹%,.0f)", money, k.capital, risk, k.risk)));
        o.limit = down(q.ask * (1 + k.entryBps / 10_000), c.tick()); if (o.limit < q.ask) o.limit = q.ask; double avg = fill(q, true, o.qty, o.limit); out.add(new Check("Enough on offer", !Double.isNaN(avg), Double.isNaN(avg) ? "Not one lot is offered up to " + f("%.2f", o.limit) : "One lot is offered up to " + f("%.2f", o.limit)));
        o.id = "LUCK:" + m.plan.symbol() + ":" + now.getEpochSecond() + ":" + (side > 0 ? "CE" : "PE"); o.checks = List.copyOf(out); return o;
    }
    /** What one unit must gain to pay the charges, the gap between bid and ask, and a little slippage. */
    double breakeven(Contract c, Quote q) { return CostModel.forKey(c.key()).roundTrip(q.ask, q.ask, c.lot()) / c.lot() + (q.ask - q.bid) + k.slippageTicks * c.tick(); }

    /** Every clear signal is written down once, also when it is not traded, and followed for a minute. */
    private void note(Machine m, int side, Contract c, Quote q, Order o, List<Check> list, Check bad, Instant now) {
        var s = m.signal; if (s != null && "LEFT".equals(s.result) && s.call == side > 0 && Duration.between(s.at, now).toSeconds() < 30) { if (bad == null) { s.reason = null; s.checks = List.copyOf(list); } return; }
        s = new LuckSignal(); s.id = m.plan.symbol() + "-" + now.getEpochSecond() + (side > 0 ? "C" : "P"); s.at = now; s.symbol = m.plan.symbol(); s.call = side > 0; s.future = m.read.price(); s.obi = m.read.obi(); s.ofi = m.read.ofi(); s.cvdZ = m.read.cvdZ(); s.market = m.read.trend() >= 0.35 ? "Trend" : "Choppy"; s.checks = List.copyOf(list); s.result = "LEFT"; s.reason = bad == null ? null : bad.name(); m.signal = s; signals.add(s); if (signals.size() > 100) signals.get(signals.size() - 101).checks = List.of(); while (signals.size() > 12_000) signals.remove(0); dirty = true;
        final var x = s; int d = side; String fut = m.plan.future(); mark(now, 1, fut, x.future, v -> x.index1 = v * d); mark(now, 5, fut, x.future, v -> x.index5 = v * d); mark(now, 60, fut, x.future, v -> x.index60 = v * d);
        if (c == null || q == null || !q.good()) return; s.option = c.key(); s.name = name(m, c); s.strike = c.strike(); s.lot = c.lot(); s.ask = q.ask; s.mid = q.mid(); if (o != null) { s.expected = o.expected; s.breakeven = o.breakeven; }
        mark(now, 1, c.key(), x.mid, v -> x.after1 = v); mark(now, 5, c.key(), x.mid, v -> x.after5 = v); mark(now, 30, c.key(), x.mid, v -> x.after30 = v); mark(now, 60, c.key(), x.mid, v -> x.after60 = v);
        marks.add(new Mark(now.plusSeconds(60), v -> { double sell = x.ask + v; x.net60 = (sell - x.ask) * x.lot - CostModel.forKey(x.option).roundTrip(x.ask, sell, x.lot); }, c.key(), x.ask, false));
    }
    private void mark(Instant now, int seconds, String key, double from, java.util.function.Consumer<Double> to) { marks.add(new Mark(now.plusSeconds(seconds), to, key, from, true)); }
    /** Looks at prices whose time has come. A price that is older than it may be leaves the answer empty. */
    private void due(Instant now) {
        var it = marks.iterator(); while (it.hasNext()) { var x = it.next(); if (now.isBefore(x.due())) continue; it.remove(); if (Duration.between(x.due(), now).toMillis() > 2000) continue; var q = quotes.get(x.key()); double px = Double.NaN; Instant at = null;
            if (q != null && q.good()) { px = x.mid() ? q.mid() : q.bid; at = q.at; } else { var m = byKey.get(x.key()); if (m != null && x.key().equals(m.plan.future()) && m.read != null && m.flow.at() != null) { px = m.flow.read(now, 0).price(); at = m.flow.at(); } }
            if (at != null && Duration.between(at, now).toMillis() <= 5000 && px > 0) { x.to().accept(px - x.from()); dirty = true; } }
    }

    /* ---------- orders and trades ---------- */
    /** At most seven pretended orders a second; the last three are kept for exits. */
    boolean order(int n, boolean entry, Instant now) { if (filled != null) tokens = Math.min(k.ordersPerSecond, tokens + Math.max(0, Duration.between(filled, now).toMillis()) * k.ordersPerSecond / 1000.0); filled = now; if (tokens < n + (entry ? k.keptForExits : 0)) return false; tokens -= n; return true; }
    /** The average price for the quantity without going beyond the limit, or NaN when the order book does not hold that much. */
    static double fill(Quote q, boolean buy, int qty, double limit) {
        var side = q.ladder == null ? List.<Ladder.Level>of() : buy ? q.ladder.asks() : q.ladder.bids(); long left = qty; double sum = 0; for (var l : side) { if (!(l.price() > 0) || l.quantity() <= 0) continue; if (buy ? l.price() > limit + 1e-9 : l.price() < limit - 1e-9) break; long n = Math.min(left, l.quantity()); sum += n * l.price(); left -= n; if (left == 0) return sum / qty; } return Double.NaN;
    }
    static double down(double v, double tick) { return Math.round(Math.floor(v / tick + 1e-6) * tick * 100) / 100.0; }
    private static double up(double v, double tick) { return Math.round(Math.ceil(v / tick - 1e-6) * tick * 100) / 100.0; }
    /** Only a price that came in after the order had time to reach the exchange may fill it. */
    private boolean later(Quote q, Instant placed) { return q != null && q.at != null && q.good() && !q.at.isBefore(placed.plusMillis(k.latencyMs)); }

    private void watch(Machine m, Instant now) { switch (m.phase) { case PENDING_ENTRY -> pending(m, now); case IN_POSITION -> hold(m, now); case EXITING -> leave(m, now); default -> { } } }

    private void pending(Machine m, Instant now) {
        var o = m.order; var q = quotes.get(o.c.key());
        if (later(q, o.placed)) { double px = fill(q, true, o.qty, o.limit); if (!Double.isNaN(px)) { bought(m, px, now); return; } }
        if (Duration.between(o.placed, now).toMillis() < k.entryMs) return;
        boolean still = m.read != null && trigger(m.read, impulse(m, now)) == (o.c.call() ? 1 : -1) && blocked(m, now) == null, near = q != null && q.good() && q.ask - o.signalAsk <= 0.3 * o.stopPts;
        if (o.tries < k.reprices && still && near && order(1, true, now)) { o.tries++; o.placed = now; o.limit = Math.max(q.ask, down(q.ask * (1 + k.entryBps / 10_000), o.c.tick())); m.why = "Order moved once, to " + o.limit; return; }
        o.signal.result = "NOT_FILLED"; o.signal.reason = near ? "The order was not filled in time" : "Price ran away from the order"; m.order = null; pause(m, 5, "The order was not filled", now); dirty = true;
    }
    private void bought(Machine m, double px, Instant now) {
        var o = m.order; var c = o.c; var t = new LuckTrade(); t.id = o.id; t.version = LuckConfig.VERSION; t.symbol = m.plan.symbol(); t.underlying = m.plan.index(); t.option = c.key(); t.name = name(m, c); t.call = c.call(); t.lot = c.lot(); t.quantity = o.qty; t.status = "OPEN"; t.market = o.market; t.signalAt = o.signal.at; t.openedAt = now; t.signalAsk = o.signalAsk; t.entry = px; t.risk = o.stopPts;
        t.stop = down(px - o.stopPts, c.tick()); t.target = up(px + k.targetR * o.stopPts, c.tick()); t.best = t.worst = t.last = px; t.future = o.future; t.expected = o.expected; t.breakeven = o.breakeven; t.checks = o.checks; t.delta = quotes.get(c.key()).delta; t.riskInr = o.stopPts * t.quantity + CostModel.forKey(t.option).roundTrip(px, Math.max(c.tick(), t.stop), t.quantity);
        trades.add(t); while (trades.size() > 5000 && !trades.get(0).open()) trades.remove(0); m.trade = t; m.order = null; m.taken++; o.signal.result = "TAKEN"; o.signal.reason = null; m.phase = Phase.IN_POSITION; m.why = "In a paper trade: " + t.name; dirty = true;
        mark(now, 1, t.option, px, v -> t.after1 = v); mark(now, 5, t.option, px, v -> t.after5 = v); double f = m.read.price(); int d = t.call ? 1 : -1; mark(now, 5, m.plan.future(), f, v -> t.afterIndex5 = v * d);
    }

    private void hold(Machine m, Instant now) {
        var t = m.trade; var q = quotes.get(t.option); long held = Duration.between(t.openedAt, now).toSeconds(); boolean fresh = q != null && q.good() && Duration.between(q.at, now).toMillis() <= 5000;
        if (fresh) {
            double b = q.bid; t.last = b; if (b > t.best) t.best = b; if (b < t.worst) t.worst = b;
            if (b <= t.stop) { exit(m, t.stop > t.entry ? "Locked profit" : "Stop", now); return; } if (b >= t.target) { exit(m, "Target", now); return; }
            if (t.best - t.entry >= k.lockFromR * t.risk) { double s = down(t.entry + k.lockShare * (t.best - t.entry), 0.05); if (s > t.stop) { t.stop = s; dirty = true; } }
            if (held >= k.stagnantSeconds && b <= t.entry) { exit(m, "Did not move in time", now); return; }
        } else if (q == null || q.at == null || Duration.between(q.at, now).toSeconds() >= k.stuckSeconds) stuck(m, "No price of " + t.name + " for " + k.stuckSeconds + " seconds while a paper trade was open");
        var r = m.read; int d = t.call ? 1 : -1; if (r != null && r.problem() == null && r.at() != null && Duration.between(r.at(), now).toSeconds() < 2 && r.obi() * d < -k.exitObi && r.slope() * d < 0) { exit(m, "Order flow turned", now); return; }
        if (held >= k.holdSeconds) { exit(m, "Time limit", now); return; } if (Candles.minuteOfDay(now) >= k.closeBy) exit(m, "End of the day", now);
    }
    private void exit(Machine m, String why, Instant now) { var t = m.trade; var q = quotes.get(t.option); t.exitReason = why; t.exitBid = q != null && q.good() ? q.bid : 0; t.exitTries = 0; m.phase = Phase.EXITING; m.exitSince = now; m.order = null; m.why = "Selling " + t.name + ": " + why.toLowerCase(Locale.ROOT); sell(m, now); dirty = true; }
    private void sell(Machine m, Instant now) {
        var t = m.trade; var q = quotes.get(t.option); if (!order(1, false, now)) return; var o = new Order(); o.placed = now; o.qty = t.quantity; o.limit = q != null && q.good() ? up(q.bid * (1 - k.exitBps / 10_000), 0.05) : 0; if (q != null && q.good() && o.limit > q.bid) o.limit = q.bid; if (t.exitTries >= 5) o.limit = 0.05; t.exitTries++; if (t.exitBid == 0 && q != null && q.good()) t.exitBid = q.bid; m.order = o;
    }
    private void leave(Machine m, Instant now) {
        var t = m.trade; var o = m.order; var q = quotes.get(t.option); if (o != null && later(q, o.placed)) { double px = fill(q, false, o.qty, o.limit); if (!Double.isNaN(px)) { sold(m, px, now); return; } }
        if (o == null || Duration.between(o.placed, now).toMillis() >= 1000) sell(m, now); // a protected sale that found no buyer is sent again with the price of now; after five tries without a limit
        if (Duration.between(m.exitSince, now).toSeconds() >= k.stuckSeconds) stuck(m, "The paper sale of " + t.name + " found no buyer for " + k.stuckSeconds + " seconds");
        if (!Candles.isSession(now)) { unsure(t, now, t.exitReason); m.trade = null; m.order = null; block(m, "The market is closed"); }
    }
    private void sold(Machine m, double px, Instant now) {
        var t = m.trade; t.exit = px; t.closedAt = now; t.status = "CLOSED"; t.quality = "CHECKED"; t.grossInr = (px - t.entry) * t.quantity; t.costsInr = CostModel.forKey(t.option).roundTrip(t.entry, px, t.quantity); t.netInr = t.grossInr - t.costsInr; t.slippageInr = ((t.entry - t.signalAsk) + (t.exitBid > 0 ? t.exitBid - px : 0)) * t.quantity; dayNet += t.netInr; m.trade = null; m.order = null; dirty = true; ladderFree(t.option);
        if (dayNet <= -k.dailyLoss) kill("The daily loss limit of ₹" + Math.round(k.dailyLoss) + " was reached"); if (t.netInr < 0) pause(m, k.afterLossSeconds, "Pause after a loss", now); else pause(m, k.afterWinSeconds, "Short pause after a trade", now);
        var l = trades.stream().filter(x -> x.counted() && x.symbol.equals(t.symbol) && x.after5 != null && Candles.day(x.closedAt).equals(day)).toList(); int n = k.toxicTrades; if (l.size() >= n && l.subList(l.size() - n, l.size()).stream().mapToDouble(x -> x.after5 / x.risk).average().orElse(0) < k.toxicR) pause(m, k.toxicMinutes * 60, "Price kept turning right after its purchases", now);
    }
    private void ladderFree(String key) { var m = byKey.get(key); if (m != null && m.plan.options().stream().noneMatch(c -> c.key().equals(key))) byKey.remove(key); }
    private void unsure(LuckTrade t, Instant now, String why) { t.status = "CLOSED"; t.quality = "UNSURE"; t.closedAt = now; t.exitReason = why; dirty = true; }
    private void pause(Machine m, int seconds, String why, Instant now) { var to = now.plusSeconds(seconds); if (m.pauseTo == null || to.isAfter(m.pauseTo)) { m.pauseTo = to; m.pauseWhy = why; } m.phase = Phase.BLOCKED; m.why = why; m.side = 0; m.leaning = null; m.checks = List.of(); }
    private void stuck(Machine m, String why) { if (!killed) kill(why); }
    void kill(String why) { if (killed) return; killed = true; killedWhy = why; dirty = true; tell.accept("Luck stopped for today", why + ". Open paper trades are still followed to their end."); }
    /** Your own switch. close = sell what is open. */
    void switchOff(boolean close, Instant now) { off = true; if (close) for (var m : machines.values()) { if (m.phase == Phase.PENDING_ENTRY) { m.order.signal.result = "NOT_FILLED"; m.order.signal.reason = "You stopped new trades"; m.order = null; block(m, "You stopped new trades"); } else if (m.phase == Phase.IN_POSITION) exit(m, "You closed it", now); } dirty = true; }
    void switchOn() { off = false; if (dayNet > -k.dailyLoss) { killed = false; killedWhy = null; } dirty = true; } // the loss limit of the day cannot be switched away

    private static String name(Machine m, Contract c) { return m.plan.symbol() + " " + (c.strike() == Math.rint(c.strike()) ? String.valueOf((long) c.strike()) : String.valueOf(c.strike())) + (c.call() ? " call" : " put"); }
    private static String f(String s, Object... a) { return String.format(Locale.ROOT, s, a); }
}
