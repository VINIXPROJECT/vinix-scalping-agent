package com.marketai.luck;

import com.marketai.audit.*;
import com.marketai.controller.NseOptionsController;
import com.marketai.domain.MarketTick;
import com.marketai.market.*;
import com.marketai.notice.Notices;
import com.marketai.phase4.Journal;
import com.marketai.strategy.ExpiryChoice;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/**
 * Runs the paper scalper Luck. Prices go into a queue and one thread of its own works through it, so Luck can never hold up the price line, the other scalpers or a stop. Saving, loading contracts and
 * drawing the screen happen on other threads. It has its own trades, limits and record, reads nothing of the other scalpers and is not read by them. There is no way from here to a broker.
 */
@Service
public class LuckDesk {
    public static final class State { public List<String> days = new ArrayList<>(); public boolean off; }
    public static final class Day { public List<LuckTrade> trades = new ArrayList<>(); public List<LuckSignal> signals = new ArrayList<>(); }
    record Event(MarketTick tick, Ladder ladder, double average) { }
    static final String STATE = "luck-v1", DAY = "luck-day-"; static final int KEEP_DAYS = 60, QUEUE = 20_000;

    private final LuckConfig k; private final Journal journal; private final Notices notices; private final MarketTickService ticks; private final NseOptionsController nse; private final AuditReference reference; private final List<String> indices; private final boolean avoidExpiryDay; private final int minDays;
    final LuckEngine engine; private final BlockingQueue<Event> queue = new ArrayBlockingQueue<>(QUEUE); private final Queue<Consumer<Instant>> orders = new ConcurrentLinkedQueue<>(); private volatile Set<String> wanted = Set.of(); private volatile boolean running = true; private Thread thread;
    private volatile Map<String, Object> live = Map.of(); private volatile Instant asked = Instant.EPOCH; private volatile String problem; private volatile Day save; private volatile boolean saveOff; private volatile List<LuckTrade> trades = List.of(); private volatile List<LuckSignal> signals = List.of(); private volatile long edition; private final State state; private volatile Map<String, String> events = Map.of();
    private final long[] lags = new long[2000]; private int lagN; private volatile long lost, seen, errors;

    @Autowired
    public LuckDesk(LuckConfig k, Journal journal, Notices notices, MarketTickService ticks, NseOptionsController nse, AuditReference reference, @Value("${strategy.underlyings:NSE_INDEX|Nifty 50,NSE_INDEX|Nifty Bank,BSE_INDEX|SENSEX}") String underlyings, @Value("${strategy.avoid-expiry-day:true}") boolean avoidExpiryDay, @Value("${strategy.scalp.min-days-to-expiry:1}") int minDays) {
        this.k = k; this.journal = journal; this.notices = notices; this.ticks = ticks; this.nse = nse; this.reference = reference; this.avoidExpiryDay = avoidExpiryDay; this.minDays = minDays; indices = Arrays.stream(underlyings.split(",")).map(String::trim).filter(x -> x.contains("_INDEX|")).toList();
        engine = new LuckEngine(k, this::tell); engine.eventToday = s -> events.get(s); state = load();
        if (!k.enabled) return; ticks.listen(this::offer); ticks.line().listen((up, at) -> { if (!up) engine.lineDown(); });
        thread = new Thread(this::work, "luck"); thread.setDaemon(true); thread.start();
    }
    private State load() {
        State s = new State(); var t = new ArrayList<LuckTrade>(); var l = new ArrayList<LuckSignal>();
        try { s = journal.load(STATE, State.class).orElseGet(State::new); for (var d : s.days) journal.load(DAY + d, Day.class).ifPresent(x -> { t.addAll(x.trades); l.addAll(x.signals); }); } catch (RuntimeException e) { problem = "Older Luck trades could not be read; they stay in the database"; }
        engine.restore(t, l, Instant.now()); if (s.off) engine.off = true; trades = List.copyOf(engine.trades); signals = List.copyOf(engine.signals); return s;
    }
    private void tell(String title, String text) { try { notices.add("Luck", "WAIT", title, text, "", "luck-" + Candles.day(Instant.now()) + "-" + text, Instant.now()); } catch (RuntimeException ignored) { } }

    /* ---------- the feed's thread: only put it in the queue ---------- */
    private void offer(MarketTick t) {
        if (!wanted.contains(t.instrumentKey())) return; var b = ticks.book(t.instrumentKey()); if (!queue.offer(new Event(t, ticks.lastLadder(t.instrumentKey()), b == null ? 0 : b.average()))) { lost++; engine.lineDown(); } // prices were lost: start again with clean numbers
    }
    /* ---------- the one working thread ---------- */
    private void work() {
        var last = Instant.EPOCH; var shown = Instant.EPOCH; var copied = Instant.EPOCH;
        while (running) try {
            var e = queue.poll(100, TimeUnit.MILLISECONDS); var now = Instant.now(); Consumer<Instant> o; while ((o = orders.poll()) != null) o.accept(now);
            if (e != null) { engine.on(e.tick(), e.ladder(), e.average(), now); seen++; lags[lagN++ % lags.length] = Duration.between(e.tick().receivedTime(), Instant.now()).toNanos() / 1000; }
            if (Duration.between(last, now).toMillis() >= 100) { engine.clock(now); last = now; }
            if (Duration.between(shown, now).toMillis() >= 500 && asked.plusSeconds(15).isAfter(now)) { live = draw(now); shown = now; }
            if (engine.dirty && Duration.between(copied, now).toMillis() >= 2000) { engine.dirty = false; copied = now; copy(now); }
        } catch (InterruptedException e) { return; } catch (RuntimeException e) { errors++; problem = "Luck had a problem with one price update: " + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : " " + e.getMessage()); }
    }
    private void copy(Instant now) {
        trades = List.copyOf(engine.trades); signals = List.copyOf(engine.signals); edition++; var today = Candles.day(now); var d = new Day(); for (var t : trades) if (Candles.day(t.openedAt).equals(today)) d.trades.add(t); for (var s : signals) if (Candles.day(s.at).equals(today)) d.signals.add(s); saveOff = engine.off; save = d;
    }
    @Scheduled(scheduler = "agents", initialDelay = 30_000, fixedDelay = 5_000)
    public void store() {
        var d = save; if (d == null) return; save = null;
        try {
            var id = Candles.day(Instant.now()).toString(); journal.save(DAY + id, d); boolean fresh = !state.days.contains(id); if (fresh) state.days.add(id); while (state.days.size() > KEEP_DAYS) journal.delete(DAY + state.days.remove(0)); if (fresh || state.off != saveOff) { state.off = saveOff; journal.save(STATE, state); } if (problem != null && problem.startsWith("Luck trades could not be saved")) problem = null;
        } catch (RuntimeException e) { if (save == null) save = d; problem = "Luck trades could not be saved; trying again"; }
    }
    @PreDestroy public void stop() { running = false; if (thread != null) { thread.interrupt(); try { thread.join(1000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } if (engine.dirty) copy(Instant.now()); } store(); }

    /** Which future and which options belong to each index right now. Loading the list of contracts may take a while, so it happens here and not in the working thread. */
    @Scheduled(scheduler = "agents", initialDelay = 35_000, fixedDelay = 15_000)
    public void contracts() {
        if (!k.enabled || !Candles.isSession(Instant.now())) return;
        try {
            var now = Instant.now(); var today = Candles.day(now); var futures = nse.futures(); var all = nse.catalog(); var plans = new ArrayList<LuckEngine.Plan>(); var ev = new HashMap<String, String>();
            for (var key : indices) { var p = plan(key, futures.get(key), all, price(key), today, avoidExpiryDay, minDays); if (p == null) continue; plans.add(p); try { for (var e : EventCalendar.applicable(reference.events(), p.symbol(), true, today, 0)) if (e.severity() == Status.BLOCK) ev.put(p.symbol(), "Today is blocked in your events file: " + e.type()); } catch (RuntimeException ignored) { } }
            events = Map.copyOf(ev); if (plans.isEmpty()) return; var keys = new HashSet<String>(); for (var p : plans) { keys.add(p.index()); keys.add(p.future()); p.options().forEach(c -> keys.add(c.key())); } for (var t : trades) if (t.open()) keys.add(t.option);
            orders.add(x -> engine.plans(plans)); wanted = Set.copyOf(keys);
        } catch (RuntimeException e) { if (live.isEmpty()) problem = "The list of contracts is not loaded yet"; }
    }
    private double price(String key) { var t = ticks.latest(key); return t == null || t.ltp() == null ? 0 : t.ltp().doubleValue(); }
    /** The options of the expiry the scalpers use (never one that expires today), twelve strikes nearest to the price. Null when something is missing. */
    static LuckEngine.Plan plan(String index, String future, List<NseOptionsController.Contract> all, double spot, LocalDate today, boolean avoidExpiryDay, int minDays) {
        if (future == null || !(spot > 0)) return null; var mine = all.stream().filter(c -> c.underlying().equals(index)).toList(); var expiry = ExpiryChoice.choose(mine.stream().map(NseOptionsController.Contract::expiry).distinct().toList(), today, avoidExpiryDay, minDays); if (expiry == null) return null;
        var o = mine.stream().filter(c -> c.expiry().equals(expiry)).sorted(Comparator.comparingDouble(c -> Math.abs(c.strike() - spot))).limit(24).map(c -> new LuckEngine.Contract(c.key(), c.type().equals("CE"), c.strike(), c.lotSize(), c.tickSize() == null || c.tickSize().signum() <= 0 ? 0.05 : c.tickSize().doubleValue(), c.expiry())).toList();
        return o.isEmpty() ? null : new LuckEngine.Plan(index, index.contains("Bank") ? "BANKNIFTY" : index.contains("Nifty") ? "NIFTY" : index.contains("SENSEX") ? "SENSEX" : index, future, o);
    }

    /* ---------- your switches ---------- */
    public void off(boolean close) { orders.add(now -> { engine.switchOff(close, now); live = draw(now); }); }
    public void on() { orders.add(now -> { engine.switchOn(); live = draw(now); }); }

    /* ---------- the screen ---------- */
    private static Map<String, Object> map(Object... kv) { var m = new LinkedHashMap<String, Object>(); for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]); return m; }
    private static Double num(double v) { return Double.isFinite(v) ? v : null; }
    /** For a test without the working thread. */
    void show(Instant now) { live = draw(now); copy(now); }
    private Map<String, Object> draw(Instant now) {
        var l = new ArrayList<Map<String, Object>>();
        for (var m : engine.machines()) {
            var r = m.read; var s = m.straddle; boolean known = r != null && r.problem() == null && m.flow.at() != null && Duration.between(m.flow.at(), now).toSeconds() <= k.gapSeconds;
            l.add(map("symbol", m.plan.symbol(), "phase", m.phase.name(), "why", m.why, "side", m.side, "checks", m.checks, "taken", m.taken, "spot", m.spot.isEmpty() ? null : m.spot.peekLast()[1], "future", r == null ? null : num(r.price()), "warm", r == null ? 0 : Math.min(k.warmSeconds, r.warm()),
                    "obi", known ? num(r.obi()) : null, "ofi", known ? num(r.ofi()) : null, "cvdZ", known ? num(r.cvdZ()) : null, "impulse", num(m.impulse), "range", known ? num(r.range()) : null, "spread", known ? num(r.spread()) : null, "pace", known ? num(r.paceRatio()) : null, "market", known ? r.trend() >= 0.35 ? "Trend" : "Choppy" : null,
                    "straddle", s == null ? null : s, "expiry", m.plan.options().isEmpty() ? null : m.plan.options().get(0).expiry(), "trade", m.trade == null ? null : row(m.trade, now)));
        }
        int n = Math.min(lagN, lags.length); var a = Arrays.copyOf(lags, n); Arrays.sort(a);
        return map("at", now, "machines", l, "off", engine.off, "killed", engine.killed, "killedWhy", engine.killedWhy, "dayNet", engine.dayNet, "speed", map("typicalMs", n == 0 ? null : a[n / 2] / 1000.0, "worstMs", n == 0 ? null : a[Math.min(n - 1, n * 99 / 100)] / 1000.0, "prices", seen, "lost", lost, "resets", engine.resets, "errors", errors));
    }
    private Map<String, Object> row(LuckTrade t, Instant now) {
        double cost = CostModel.forKey(t.option).roundTrip(t.entry, Math.max(0.05, t.last), t.quantity); return map("id", t.id, "name", t.name, "call", t.call, "lot", t.lot, "entry", t.entry, "stop", t.stop, "target", t.target, "last", t.last, "money", t.entry * t.quantity, "risk", t.riskInr, "net", (t.last - t.entry) * t.quantity - cost, "secondsLeft", Math.max(0, k.holdSeconds - Duration.between(t.openedAt, now).toSeconds()), "openedAt", t.openedAt);
    }
    private long statsOf = -1; private Map<String, Object> stats = Map.of();
    private synchronized Map<String, Object> stats() {
        long e = edition; if (e == statsOf && !stats.isEmpty()) return stats; var t = trades; var s = signals; var today = Candles.day(Instant.now()); var now = t.stream().filter(x -> x.closedAt != null && Candles.day(x.closedAt).equals(today)).toList(); var done = t.stream().filter(x -> !x.open()).toList(); var lookToday = s.stream().filter(x -> Candles.day(x.at).equals(today)).toList();
        stats = map("today", LuckStats.of("Today", now), "total", LuckStats.of("All", t), "unsure", t.stream().filter(x -> "UNSURE".equals(x.quality)).count(), "by", map("Index", LuckStats.by(t, x -> x.symbol), "Side", LuckStats.by(t, x -> x.call ? "Call" : "Put"), "Market", LuckStats.by(t, x -> x.market), "How it ended", LuckStats.by(t, x -> x.exitReason)), "proof", LuckStats.proof(t, k),
                "signalsToday", LuckStats.signals(lookToday), "signalsAll", LuckStats.signals(s), "expected", LuckStats.mean(s.stream().filter(x -> x.after60 != null && x.expected > 0).toList(), x -> x.expected), "came", LuckStats.mean(s.stream().filter(x -> x.after60 != null && x.expected > 0).toList(), x -> x.after60),
                "trades", last(done, 100), "signals", last(s, 60)); statsOf = e; return stats;
    }
    private static <T> List<T> last(List<T> l, int n) { var o = new ArrayList<>(l.subList(Math.max(0, l.size() - n), l.size())); Collections.reverse(o); return o; }
    public Map<String, Object> view() {
        var now = Instant.now(); asked = now; var m = new LinkedHashMap<String, Object>(); m.put("now", now); m.put("version", LuckConfig.VERSION); m.put("enabled", k.enabled); m.put("session", Candles.isSession(now)); m.put("problem", problem); m.put("live", live); m.putAll(stats());
        m.put("rules", map("from", LuckConfig.hm(k.from), "lastEntry", LuckConfig.hm(k.lastEntry), "closeBy", LuckConfig.hm(k.closeBy), "minObi", k.minObi, "minCvdZ", k.minCvdZ, "edge", k.edge, "hold", k.holdSeconds, "stagnant", k.stagnantSeconds, "targetR", k.targetR, "dailyLoss", k.dailyLoss, "perIndex", k.tradesPerIndex, "capital", k.capital, "risk", k.risk, "warm", k.warmSeconds)); return m;
    }
}
