package com.marketai.commodity;

import com.marketai.audit.Ohlcv;
import com.marketai.notice.Notices;
import com.marketai.phase4.Journal;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.*;
import java.util.*;

/**
 * The strategy lab: every configuration trades on paper on its own, with its own account, limits and record, on live prices. PAPER ONLY: this class knows the market data and nothing that can place an
 * order. It works beside the main commodity strategy and never changes it. Rules decide; a learned model only writes its opinion next to a trade.
 */
@Service
public class LabDesk {
    /** A setup that was left out. checks = only those that said no, each with the value and the limit. */
    public static final class Left { public String key, configId, version, commodity, name, contract; public int side, frame, looks; public Instant at, first; public double price; public List<Check> checks = List.of(); public boolean tradedLater; }
    public static final class State { public Set<String> off = new TreeSet<>(); public boolean first = true, killed; public String killedWhy; public Map<String, Integer> reasons = new TreeMap<>(); public List<Left> left = new ArrayList<>(); public List<String> days = new ArrayList<>(); public long next = 1; }
    public static final class Day { public List<PaperTrade> trades = new ArrayList<>(); }

    /** What is known about one commodity. */
    static final class Side { CommodityData.Contract contract; List<Ohlcv> bars = List.of(); Tech t5, t15, t60; Instant looked, triedFor; int tries; Ohlcv check; Depth.Unit unit; CommodityBroker.Quote quote; Double margin; Instant marginAt = Instant.EPOCH; String note = "Waiting for prices"; Regime r5 = Regime.UNKNOWN, r15 = Regime.UNKNOWN; FlowView flow; Instant kept = Instant.EPOCH; }
    /** One order that passed everything known before the price. */
    record Order(Plan plan, Family.Setup setup, LabRules.Scene scene, double stop, List<Check> checks, String key) { }

    static final String KEY = "commodity-lab-v1", DAY = "commodity-lab-v1-day-"; static final int KEEP_LEFT = 400; private static final ZoneId IST = MarketHours.IST;
    private final CommodityConfig k; private final LabConfig c; private final CommodityData data; private final InventoryWatch inventory; private final CommodityDesk desk; private final CommodityFeed feed; private final CandleArchive archive; private final CommodityMl ml; private final Notices notices; private final Journal journal; private final Clock clock;
    private final Map<String, Side> live = new LinkedHashMap<>(); private final State state; private final List<PaperTrade> trades = new ArrayList<>(); private final Map<String, List<PaperTrade>> byPlan = new HashMap<>(); private final Set<String> used = new HashSet<>(); private final Set<String> dirtyDays = new TreeSet<>(); private volatile boolean dirty, caughtUp; private volatile String problem; private Instant quotesAt = Instant.EPOCH, savedAt = Instant.EPOCH; private volatile Instant quoteOk;

    @Autowired public LabDesk(CommodityConfig k, LabConfig c, CommodityData data, InventoryWatch inventory, CommodityDesk desk, CommodityFeed feed, CandleArchive archive, CommodityMl ml, Notices notices, Journal journal) { this(k, c, data, inventory, desk, feed, archive, ml, notices, journal, Clock.systemUTC()); }
    LabDesk(CommodityConfig k, LabConfig c, CommodityData data, InventoryWatch inventory, CommodityDesk desk, CommodityFeed feed, CandleArchive archive, CommodityMl ml, Notices notices, Journal journal, Clock clock) {
        this.k = k; this.c = c; this.data = data; this.inventory = inventory; this.desk = desk; this.feed = feed; this.archive = archive; this.ml = ml; this.notices = notices; this.journal = journal; this.clock = clock;
        State s = null; try { s = journal.load(KEY, State.class).orElse(null); if (s != null) for (var d : s.days) journal.load(DAY + d, Day.class).ifPresent(x -> x.trades.forEach(this::remember)); } catch (RuntimeException e) { problem = "Saved lab trades could not be read, so no new lab trades are opened"; }
        state = s == null ? new State() : s; if (state.first) { state.first = false; state.off.addAll(c.off); dirty = true; } for (var x : CommoditySpec.ALL) live.put(x.id(), new Side()); if (ml != null) ml.source(this::trades);
    }
    private void remember(PaperTrade t) { trades.add(t); byPlan.computeIfAbsent(t.configId, x -> new ArrayList<>()).add(t); if (t.signalKey != null) used.add(t.signalKey); }

    /* ---------- timed jobs ---------- */

    @Scheduled(scheduler = "commodity", initialDelay = 55_000, fixedDelay = 5_000)
    public void line() {
        if (!c.enabled) return; var now = clock.instant(); var h = desk.hours(); var keys = new LinkedHashSet<String>(); for (var s : CommoditySpec.ALL) { var x = desk.contract(s.id()); if (x != null) keys.add(x.key()); } if (!c.feed) return;
        var said = feed.keep(keys, data.loggedIn() && h != null && h.trading(now)); if (said != null) tell(said.equals("DOWN") ? "WAIT" : "GOOD", said.equals("DOWN") ? "Commodity live prices stopped" : "Commodity live prices are back", said.equals("DOWN") ? "Connecting again. Open paper trades are still looked after with normal price calls; order-flow strategies wait." : "Order flow is counted again from now.", "feed-" + said + "-" + now.getEpochSecond() / 600, now);
    }
    /** Exits first, every two seconds with a trade open. */
    @Scheduled(scheduler = "commodity", initialDelay = 58_000, fixedDelay = 1_000)
    public void prices() {
        if (!c.enabled || data.loginProblem() != null) { save(); return; } var now = clock.instant(); boolean open; var keys = new LinkedHashSet<String>(); synchronized (this) { open = trades.stream().anyMatch(PaperTrade::open); for (var t : trades) if (t.open()) keys.add(t.contractKey); for (var l : live.values()) if (l.contract != null) keys.add(l.contract.key()); }
        var h = desk.hours(); if (keys.isEmpty() || h == null || !open && !h.trading(now) || Duration.between(quotesAt, now).toMillis() < (open ? 1_900 : 9_900)) { save(); return; }
        quotesAt = now; try { var q = data.quotes(keys, clock.instant()); quoteOk = clock.instant(); if (String.valueOf(problem).startsWith("Prices")) { problem = null; tell("GOOD", "Commodity prices are back", "Open paper trades are checked again.", "px-back-" + now.getEpochSecond() / 600, now); } onQuotes(q, clock.instant()); }
        catch (RuntimeException e) { if (problem == null) { problem = "Prices could not be read; open trades are checked as soon as they are back"; tell("WAIT", "Commodity prices could not be read", "No new lab trades until they are back.", "px-down-" + now.getEpochSecond() / 600, now); } } save();
    }
    @Scheduled(scheduler = "commodity", initialDelay = 60_000, fixedDelay = 4_000)
    public void candles() {
        if (!c.enabled || data.loginProblem() != null) return; var now = clock.instant(); if (!caughtUp) catchUp(now);
        for (var s : CommoditySpec.ALL) try { refresh(s, now); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; } catch (RuntimeException e) { synchronized (this) { live.get(s.id()).note = "Candles could not be read; no new trades until they are back"; } }
    }

    private void refresh(CommoditySpec s, Instant now) throws InterruptedException {
        Side l; String key; boolean first; var want = Instant.ofEpochSecond(now.getEpochSecond() / 300 * 300).minusSeconds(300); var h = desk.hours(); var x = desk.contract(s.id()); if (x == null) return;
        synchronized (this) {
            l = live.get(s.id()); if (l.contract == null || !l.contract.key().equals(x.key())) { l = new Side(); l.contract = x; l.unit = new Depth.Unit(x.lotSize()); live.put(s.id(), l); } key = x.key(); first = l.t5 == null;
            if (!first && (h == null || h.open() == null || now.isBefore(h.open().plusSeconds(300)) || now.isAfter(h.close().plusSeconds(600)) || !l.looked.isBefore(want) || now.getEpochSecond() % 300 < CommodityDesk.SETTLE)) return; if (want.equals(l.triedFor)) { if (l.tries >= 12) return; l.tries++; } else { l.triedFor = want; l.tries = 1; }
        }
        if (l.marginAt.isBefore(now.minusSeconds(21_600))) { l.marginAt = now; try { l.margin = data.margin(x); } catch (RuntimeException e) { l.margin = null; } }
        var day = now.atZone(IST).toLocalDate(); var bars = first ? data.candles(key, 5, day.minusDays(24), day.minusDays(1), true) : data.today(key, 5); List<Order> orders;
        synchronized (this) { if (live.get(s.id()) != l || !first && !settled(l, bars, clock.instant())) return; orders = take(s, l, bars, clock.instant()); }
        if (first || l.kept.isBefore(now.minusSeconds(3_600))) { l.kept = now; archive.add(s.id(), key, x.expiry(), bars.stream().filter(b -> !b.time().plusSeconds(300).isAfter(now)).toList()); }
        if (!orders.isEmpty()) { Map<String, CommodityBroker.Quote> q = Map.of(); try { q = data.quotes(List.of(key), clock.instant()); quoteOk = clock.instant(); } catch (RuntimeException ignored) { } synchronized (this) { var seen = q.get(key); if (seen != null) { l.quote = seen; l.unit.see(seen.depth()); } for (var o : orders) fill(s, l, o, seen, clock.instant()); } } // a price asked for this moment, not the one from the screen
    }
    /** A candle counts when two looks in a row show the same: Upstox still corrects it for some seconds. */
    private boolean settled(Side l, List<Ohlcv> bars, Instant now) { Ohlcv n = null; for (var b : bars) if (!b.time().plusSeconds(300).isAfter(now) && (n == null || b.time().isAfter(n.time()))) n = b; if (n == null) return false; if (n.equals(l.check) || l.tries >= 10) return true; l.check = n; return false; }

    /** Adds the finished candles and gives back the orders that may be tried now. */
    synchronized List<Order> take(CommoditySpec s, Side l, List<Ohlcv> bars, Instant now) {
        var m = new TreeMap<Instant, Ohlcv>(); for (var b : l.bars) m.put(b.time(), b); for (var b : bars) if (!b.time().plusSeconds(300).isAfter(now)) m.put(b.time(), b); if (m.isEmpty()) { l.note = "No candles for this contract yet"; return List.of(); }
        var newest = m.lastKey(); if (l.looked != null && !newest.isAfter(l.looked)) return List.of(); while (m.size() > 4000) m.pollFirstEntry(); l.bars = new ArrayList<>(m.values()); l.looked = newest; var end = newest.plusSeconds(300);
        l.t5 = new Tech(l.bars, 5, c.openingMinutes); var b15 = Tech.bigger(l.bars, 15); if (end.getEpochSecond() % 900 != 0) b15.remove(b15.size() - 1); var b60 = Tech.bigger(l.bars, 60); l.t15 = b15.isEmpty() ? null : new Tech(b15, 15, c.openingMinutes); l.t60 = new Tech(b60, 60, 60);
        double adx = c.tune.get(s.id()).adxTrend; l.r5 = Regime.read(l.t5, l.t5.n - 1, adx); l.r15 = l.t15 == null ? Regime.UNKNOWN : Regime.read(l.t15, l.t15.n - 1, adx); long today = Tech.day(newest); var td = l.bars.stream().filter(b -> Tech.day(b.time()) == today).toList(); int i5 = l.t5.n - 1; l.flow = c.feed ? feed.view(l.contract.key(), td, l.t5.s.atr[i5], Double.isFinite(l.t5.vwap[i5]) ? l.t5.vwap[i5] : null) : null;
        for (var t : List.copyOf(trades)) if (t.open() && t.commodity.equals(s.id()) && t.contractKey.equals(l.contract.key())) { var tech = t.frame == 5 ? l.t5 : end.getEpochSecond() % 900 == 0 ? l.t15 : null; if (tech == null) continue; var ev = new ArrayList<TradeManager.Event>(); var why = TradeManager.bar(t, tech, tech.n - 1, end, s, ev); if (why != null && t.exitAsked == null) t.exitAsked = why; warn(t, tech, l.flow); touch(t); }
        var h = desk.hours(); long late = Duration.between(end, now).getSeconds(); if (h == null || !h.trading(now) || late > 240) { l.note = h != null && h.trading(now) ? "The last candle is too old to trade from" : "The market is closed"; return List.of(); } l.note = "Watching";
        var gates = gates(s, l, now); var out = new ArrayList<Order>(); var exp = l.contract.expiry(); Integer dte = exp == null ? null : (int) Duration.between(now.atZone(IST).toLocalDate().atStartOfDay(), exp.atStartOfDay()).toDays(); var event = LabRules.event(s, inventory.calendar(), now, k);
        for (var p : c.plans) {
            if (state.off.contains(p.id()) || p.frame() == 15 && (end.getEpochSecond() % 900 != 0 || l.t15 == null)) continue; var t = p.frame() == 5 ? l.t5 : l.t15; if (p.emaPeriod() != 50) t = new Tech(p.frame() == 5 ? l.bars : b15, p.frame(), c.openingMinutes, p.emaPeriod()); int i = t.n - 1; var u = p.family().look(t, i, p.side(), k, s, l.flow); if (u == null) continue;
            var key = String.join("|", p.id(), Plan.VERSION, l.contract.key(), String.valueOf(exp), String.valueOf(u.origin())); if (used.contains(key)) continue; var x = LabRules.scene(s, t, p.frame() == 5 ? l.t15 : l.t60, i, c, l.flow, dte, event); double stop = LabRules.stop(p, u, x); var checks = new ArrayList<>(LabRules.before(p, u, x, stop, k, c)); checks.addAll(gates); checks.add(MarketHours.filter(t.s, i, now, k));
            var o = new Order(p, u, x, stop, checks, key); if (checks.stream().allMatch(Check::passed)) out.add(o); else leave(s, l, o, u.price(), checks, now);
        }
        return out;
    }

    /** The same for every strategy: may anything be opened at all right now? */
    List<Check> gates(CommoditySpec s, Side l, Instant now) {
        var g = new ArrayList<Check>(); var h = desk.hours(); g.add(Check.of("Paper only", k.paper(), k.paper() ? "On" : "The mode in the settings is not \"paper\"")); g.add(Check.of("Emergency stop", !state.killed, state.killed ? "Pressed: " + state.killedWhy : "Not pressed")); g.add(Check.of("Restart check", caughtUp && problem == null, caughtUp ? problem == null ? "Done" : problem : "Open trades from before the restart are still being checked")); g.add(size(s, l.contract));
        if (h == null || h.open() == null || !h.trading(now)) g.add(Check.of("Trading hours", false, "Closed or not known")); else { var from = h.open().plusSeconds(60L * k.skipOpenMinutes); var to = h.close().minusSeconds(60L * k.lastEntryBeforeClose); g.add(Check.of("Trading hours", !now.isBefore(from) && now.isBefore(to), "New trades from " + InventoryWatch.clock(from) + " to " + InventoryWatch.clock(to))); }
        if (s.inventory().isEmpty()) g.add(Check.of("Inventory report", true, "None for " + s.name())); else { var v = inventory.state(s.inventory(), now); g.add(Check.of("Inventory report", v.clear(), v.text())); } return g;
    }
    /** Lot, multiplier and price step must be what this app counts with, or no trade is opened. Upstox writes some price steps in paise. */
    static Check size(CommoditySpec s, CommodityData.Contract x) {
        if (x == null) return Check.unknown("Contract size", "No contract yet"); if (!(x.lotSize() > 0) || !(x.multiplier() > 0)) return Check.unknown("Contract size", "The broker's list gives no lot size"); if (x.warning() != null) return Check.of("Contract size", false, x.warning()); if (!(x.tick() > 0)) return Check.unknown("Contract size", "The broker's list gives no price step");
        boolean ok = Math.abs(x.tick() - s.tick()) < 1e-9 || Math.abs(x.tick() - 100 * s.tick()) < 1e-7; return Check.of("Contract size", ok, ok ? "Matches the broker's list" : "The broker's price step is " + x.tick() + ", this app counts with " + s.tick());
    }

    void fill(CommoditySpec s, Side l, Order o, CommodityBroker.Quote q, Instant now) {
        var p = o.plan; var checks = new ArrayList<>(o.checks); var tune = c.tune.get(s.id()); if (used.contains(o.key) || state.off.contains(p.id())) return; double entry = o.setup.price(), target = LabRules.target(p, entry, o.stop, s); LabRules.Quote4 seen = null; double slip = 0; Double real = null; double lots = 0;
        if (state.killed) checks.add(Check.of("Emergency stop", false, "Pressed"));
        if (q == null || q.seenAt() == null || Duration.between(q.seenAt(), now).getSeconds() > c.freshSeconds || !q.fresh(now, CommodityBroker.TRADED_WITHIN)) checks.add(Check.of("Fresh price", false, q == null ? "No price came" : "Last trade " + (q.tradedAt() == null ? "not known" : Duration.between(q.tradedAt(), now).getSeconds() + " seconds ago") + " (limit " + CommodityBroker.TRADED_WITHIN + ")"));
        else {
            double spread = q.spreadPct(); checks.add(Check.of("Gap between buyer and seller", spread <= tune.maxSpreadPct, String.format(Locale.ROOT, "%.3f%% (limit %.2f%%)", spread, tune.maxSpreadPct))); var unit = l.unit.value();
            if (q.depth() == null) checks.add(Check.unknown("Waiting orders", "None were sent")); else if (unit == null) checks.add(Check.unknown("Waiting orders", l.unit.text())); else { var f = q.depth().take(p.side(), 1, unit, c.depthBuffer); lots = f.available(); checks.add(Check.of("Waiting orders", f.price() != null, f.price() != null ? String.format(Locale.ROOT, "%.0f lots offered (needs %.0f)", f.available(), c.depthBuffer) : f.problem())); real = f.price(); }
            if (real != null) { double v = real + p.side() * k.slippageTicks * s.tick(); entry = p.side() > 0 ? s.up(v) : s.down(v); target = LabRules.target(p, entry, o.stop, s); slip = p.side() * (entry - (q.bid() + q.ask()) / 2) * s.perPoint(); seen = new LabRules.Quote4(spread, lots); }
        }
        double margin = Account.margin(s, c, entry, l.margin), loss = Risk.loss(s, k, p.side(), entry, o.stop); var mine = byPlan.getOrDefault(p.id(), List.of()); checks.addAll(LabRules.after(p, o.setup, o.scene, entry, o.stop, target, k, c)); checks.addAll(Risk.day(s, k, mine, now, loss)); checks.addAll(Account.money(s, c, mine, now, p.side(), loss, margin));
        if (real == null || !checks.stream().allMatch(Check::passed)) { leave(s, l, o, entry, checks, now); return; }
        var t = LabRules.trade(p, o.setup, o.scene, entry, o.stop, target, now, k, c, margin, seen); t.id = String.format("L%06d", state.next++); t.contractKey = l.contract.key(); t.contract = l.contract.symbol(); t.instrument = l.contract.key(); t.expiry = l.contract.expiry(); t.signalKey = o.key; t.signalOrigin = o.setup.origin(); t.slippageInr = slip; t.checks = List.of(); if (ml != null) ml.opinion(p, t); remember(t); touch(t); state.left.stream().filter(x -> o.key.equals(x.key)).forEach(x -> x.tradedLater = true);
    }
    private void leave(CommoditySpec s, Side l, Order o, double price, List<Check> checks, Instant now) {
        var bad = checks.stream().filter(x -> !x.passed()).toList(); var x = state.left.stream().filter(y -> o.key.equals(y.key)).findFirst().orElse(null);
        if (x == null) { x = new Left(); x.key = o.key; x.configId = o.plan.id(); x.version = Plan.VERSION; x.commodity = s.id(); x.name = s.name(); x.side = o.plan.side(); x.frame = o.plan.frame(); x.first = now; x.contract = l.contract.symbol(); state.left.add(x); while (state.left.size() > KEEP_LEFT) state.left.remove(0); for (var b : bad) state.reasons.merge(o.plan.family().id + "|" + s.id() + "|" + o.plan.frame() + "|" + b.name(), 1, Integer::sum); } x.at = now; x.looks++; x.price = price; x.checks = bad; dirty = true;
    }

    /* ---------- open trades ---------- */

    /** Exits never ask for depth, spread, margin or a model. VERIFIED = a fresh price with a buyer and seller; ESTIMATED = worked out from a price that was not; UNVERIFIED = no usable price at all. */
    synchronized void onQuotes(Map<String, CommodityBroker.Quote> q, Instant now) {
        for (var l : live.values()) if (l.contract != null && q.containsKey(l.contract.key())) { l.quote = q.get(l.contract.key()); if (l.unit != null) l.unit.see(l.quote.depth()); }
        for (var t : List.copyOf(trades)) {
            if (!t.open()) continue; var s = CommoditySpec.of(t.commodity); var x = q.get(t.contractKey); var end = squareOff(t); var report = LabRules.reportExit(s, inventory.calendar(), t.openedAt); if (t.exitAsked == null) { if (!now.isBefore(end)) t.exitAsked = "End of the trading day"; else if (report != null && !now.isBefore(report)) t.exitAsked = "Before the inventory report"; else if (t.holdMinutes != null && !now.isBefore(t.openedAt.plusSeconds(60L * t.holdMinutes))) t.exitAsked = "Time limit"; else if (state.killed && String.valueOf(state.killedWhy).endsWith("closed")) t.exitAsked = "Emergency stop"; }
            boolean two = x != null && x.bid() > 0 && x.ask() >= x.bid(), fresh = two && x.fresh(now, CommodityBroker.TRADED_WITHIN); double p = two ? t.side > 0 ? x.bid() : x.ask() : 0; var before = t.status;
            if (fresh && x.tradedAt().isAfter(t.openedAt)) { TradeManager.price(t, p, now, k, s); if (t.open() && t.exitAsked != null) TradeManager.close(t, TradeManager.slip(t, p, k, s), now, t.exitAsked, k, s); if (!t.open()) t.exitQuality = "VERIFIED"; }
            else if (t.exitAsked != null && !now.isBefore(end.plusSeconds(300))) { double y = two ? p : x != null && x.last() > 0 ? x.last() : t.last; TradeManager.close(t, TradeManager.slip(t, y, k, s), now, t.exitAsked + (two ? " (old price)" : " (no price)"), k, s); t.exitQuality = two ? "ESTIMATED" : "UNVERIFIED"; }
            if (!t.open()) { t.estimatedExit = !"VERIFIED".equals(t.exitQuality); if (two && !"Target reached".equals(t.exitReason)) t.slippageInr += Math.abs((x.bid() + x.ask()) / 2 - t.exit) * s.perPoint(); if (!s.inventory().isEmpty() && !inventory.calendar().next(s.inventory(), t.openedAt).isAfter(t.closedAt)) t.event = "DURING"; } if (!t.open() || !before.equals(t.status) || Duration.between(savedAt, now).getSeconds() >= 30) touch(t);
        }
    }
    private void warn(PaperTrade t, Tech m, FlowView f) { var w = new ArrayList<String>(); var g = f == null ? null : f.of(t.side); if (g != null && g.agree() != null && g.agree() <= -0.6) w.add("estimated order flow has turned"); if (g != null && "BEARISH".equals(g.divergence())) w.add("price and order flow disagree"); var x = m.of(t.side); int i = m.n - 1; if (x.s.c[i] < x.e20[i] && x.s.c[i] < x.vwap[i]) w.add("price is beyond the 20 EMA and the day's average"); t.warning = w.isEmpty() ? null : String.join(", ", w); }
    private Instant squareOff(PaperTrade t) { var d = t.openedAt.atZone(IST).toLocalDate(); var h = desk.hours(); if (h != null && h.date().equals(d) && h.close() != null) return h.close().minusSeconds(60L * k.squareOffBeforeClose); var u = MarketHours.usual(d); return u.close() == null ? t.openedAt : u.close().minusSeconds(60L * k.squareOffBeforeClose); }

    /** After a restart: plays the candles that were missed. Until that is done nothing new is opened. */
    void catchUp(Instant now) {
        List<PaperTrade> l; synchronized (this) { l = trades.stream().filter(PaperTrade::open).toList(); } var got = new HashMap<String, List<Ohlcv>>();
        for (var t : l) try { var d = t.openedAt.atZone(IST).toLocalDate(); var key = t.contractKey + d; if (!got.containsKey(key)) got.put(key, d.equals(now.atZone(IST).toLocalDate()) ? data.today(t.contractKey, 5) : data.candles(t.contractKey, 5, d, d, false)); synchronized (this) { replay(t, got.get(key), now); } } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; } catch (RuntimeException e) { return; } caughtUp = true;
    }
    void replay(PaperTrade t, List<Ohlcv> bars, Instant now) {
        var s = CommoditySpec.of(t.commodity); var end = squareOff(t); var from = t.checkedTo == null ? t.openedAt : t.checkedTo; Ohlcv prev = null; var hold = t.holdMinutes == null ? null : t.openedAt.plusSeconds(60L * t.holdMinutes); var report = LabRules.reportExit(s, inventory.calendar(), t.openedAt);
        for (var b : bars) { var at = b.time().plusSeconds(300); if (b.time().isBefore(from) || at.isAfter(now)) continue; if (!b.time().isBefore(end)) break; prev = b; TradeManager.candle(t, b.open(), b.high(), b.low(), b.close(), at, k, s); if (!t.open()) break; var why = hold != null && !at.isBefore(hold) ? "Time limit" : report != null && !at.isBefore(report) ? "Before the inventory report" : null; if (why != null) { TradeManager.close(t, TradeManager.slip(t, b.close(), k, s), at, why, k, s); break; } }
        if (t.open() && !now.isBefore(end)) TradeManager.close(t, TradeManager.slip(t, prev == null ? t.last : prev.close(), k, s), end, "End of the trading day", k, s); if (!t.open()) { t.exitQuality = prev == null ? "UNVERIFIED" : "ESTIMATED"; t.estimatedExit = true; } touch(t);
    }

    /* ---------- switches ---------- */

    public synchronized void set(String id, boolean on) {
        var f = Family.of(id); var ids = c.plans.stream().filter(p -> f != null ? p.family() == f : p.id().equals(id)).map(Plan::id).toList(); if (ids.isEmpty()) throw new IllegalArgumentException("Unknown strategy " + id); if (on) state.off.removeAll(ids); else state.off.addAll(ids); dirty = true;
    }
    /** Nothing new is opened, by the lab or by the main commodity strategy. close = also end the open lab trades at the next real price. Exits go on in any case. */
    public void kill(boolean close) { var now = clock.instant(); synchronized (this) { state.killed = true; state.killedWhy = "at " + InventoryWatch.clock(now) + (close ? ", open trades are closed" : ", open trades go on"); dirty = true; } desk.on(false); tell("BAD", "Commodity emergency stop", "No new commodity paper trades. " + (close ? "Open lab trades are closed at the next real price." : "Open trades keep their stop and target."), "kill-" + now.getEpochSecond(), now); save(); }
    public void resume() { synchronized (this) { state.killed = false; state.killedWhy = null; dirty = true; } desk.on(true); save(); }

    private void touch(PaperTrade t) { dirtyDays.add(t.openedAt.atZone(IST).toLocalDate().toString()); dirty = true; }
    private void tell(String tone, String title, String text, String key, Instant now) { try { notices.add("Commodity lab", tone, title, text, "MCX", "cl-" + key, now); } catch (RuntimeException ignored) { } }
    void save() {
        if (!dirty || Duration.between(savedAt, clock.instant()).getSeconds() < 5) return; synchronized (this) {
            savedAt = clock.instant(); try { for (var d : List.copyOf(dirtyDays)) { var x = new Day(); for (var t : trades) if (t.openedAt.atZone(IST).toLocalDate().toString().equals(d)) x.trades.add(t); journal.save(DAY + d, x); if (!state.days.contains(d)) state.days.add(d); dirtyDays.remove(d); } journal.save(KEY, state); dirty = false; } catch (RuntimeException e) { problem = "Lab trades could not be saved; no new ones until that works"; return; } if (String.valueOf(problem).startsWith("Lab trades could not")) problem = null; }
    }

    /* ---------- for the screen, the models and the tests ---------- */
    synchronized List<PaperTrade> closedTrades() { return trades.stream().filter(t->!t.open()).toList(); }
    synchronized List<PaperTrade> trades() { return List.copyOf(trades); } synchronized Side side(String id) { return live.get(id); } State state() { return state; } void ready(boolean b) { caughtUp = b; } boolean caught() { return caughtUp; } String problem() { return problem; } Instant quoteOk() { return quoteOk; } synchronized Set<String> off() { return new TreeSet<>(state.off); } synchronized List<Left> left() { return List.copyOf(state.left); } synchronized Map<String, Integer> reasons() { return new TreeMap<>(state.reasons); }
}
