package com.marketai.flow;

import com.marketai.audit.*;
import com.marketai.controller.NseOptionsController;
import com.marketai.market.MarketTickService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;

/**
 * Who is in control right now, for the three indices (read from their futures, because an index has no volume) and every F&O stock the app streams, plus buy and sell zones for
 * the strongest names. It uses the one Upstox connection the app already has. It informs: it never places an order and never blocks one.
 */
@Service
public class FlowBoard {
    public record Row(String key, String symbol, boolean index, double price, double changePct, Double vwapPct, Double buyPct, Double imbalance, FlowSigns.Flow flow, int strength, double seen,
                      Double oiChangePct, String positions, Double heavyUp, List<Zones.Zone> zones, double atr) {
        /** The zone on the side of the flow, within 1.5% of price. */
        public Zones.Zone zone() { return flow.side() == 0 ? null : Zones.nearest(zones, flow.side() > 0, price, price * 0.015); }
    }
    /** A stock with a strong flow that is at or near a fresh zone on the same side. Levels are prices of the stock. */
    public record Idea(String key, String symbol, boolean buy, double price, double zoneLow, double zoneHigh, double stop, double target, int agree, int n, int strength, int quality, String why, Instant at) {}
    public record Snap(Instant at, List<Row> indices, List<Row> buyers, List<Row> sellers, int stocks, int up, int down, List<Idea> ideas, Instant since) {}

    static final int MIN_AGREE = 4, MIN_STRENGTH = 65, MIN_QUALITY = 70, HOLD_SECONDS = 60, FROM = 9 * 60 + 45, TO = 14 * 60 + 30, DETAIL = 6;
    static final double NEAR = 0.5;

    private final NseOptionsController nse; private final MarketTickService ticks; private final FlowTracker tracker; private final AuditData data;
    private final List<String> indexKeys; private final Map<String, List<String>> heavy = new HashMap<>();
    private volatile Snap snap; private volatile Map<String, Row> known = Map.of(); private final FlowRecord record; private final DayPaths paths;
    private final Map<String, List<Ohlcv>> barsOf = new java.util.concurrent.ConcurrentHashMap<>(); private final Map<String, Instant> strongSince = new HashMap<>();

    public FlowBoard(NseOptionsController nse, MarketTickService ticks, FlowTracker tracker, AuditData data, FlowRecord record, DayPaths paths,
                     @Value("${strategy.underlyings:NSE_INDEX|Nifty 50,NSE_INDEX|Nifty Bank,BSE_INDEX|SENSEX}") String indices,
                     @Value("${flow.heavy.index:HDFCBANK,RELIANCE,ICICIBANK,BHARTIARTL,INFY,LT,ITC,SBIN,AXISBANK,TCS}") String heavyIndex,
                     @Value("${flow.heavy.bank:HDFCBANK,ICICIBANK,SBIN,AXISBANK,KOTAKBANK}") String heavyBank) {
        this.nse = nse; this.ticks = ticks; this.tracker = tracker; this.data = data; this.record = record; this.paths = paths;
        this.indexKeys = split(indices).stream().filter(k -> k.contains("_INDEX|")).toList();
        for (String k : indexKeys) heavy.put(k, split(k.contains("Bank") ? heavyBank : heavyIndex));
    }
    private static List<String> split(String s) { return Arrays.stream(s.split(",")).map(String::trim).filter(x -> !x.isEmpty()).toList(); }

    public Snap snap() { return snap; }
    /** Every share of the last look, by name. */
    public List<Row> stocks() { return known.values().stream().filter(r -> !r.index()).sorted(Comparator.comparing(Row::symbol)).toList(); }
    /** The finished 3-minute candles behind a row's zones. */
    public List<Ohlcv> bars(String key) { return barsOf.getOrDefault(key, List.of()); }

    /** One share somebody clicked on: its row with candles and zones. Candles missing or older than five minutes are asked for and are there at the next call. Null for an unknown name. */
    public Row open(String symbol, Instant now) {
        var r = known.values().stream().filter(x -> !x.index() && x.symbol().equalsIgnoreCase(symbol)).findFirst().orElse(null);
        if (r == null) return null;
        var p = data.peek(r.key());
        if (p == null || Candles.isSession(now) && p.intraday().plusSeconds(300).isBefore(now)) pack(r.key(), 300, now);
        var bars = threeMinutes(p, now); if (bars.isEmpty()) return r;
        barsOf.put(r.key(), bars); double vwap = r.vwapPct() == null ? 0 : r.price() / (1 + r.vwapPct() / 100);
        return new Row(r.key(), r.symbol(), false, r.price(), r.changePct(), r.vwapPct(), r.buyPct(), r.imbalance(), r.flow(), r.strength(), r.seen(), r.oiChangePct(), r.positions(), null,
                Zones.find(bars, r.price(), vwap > 0 ? vwap : null, Candles.minuteOfDay(now)), Zones.averageRange(bars, bars.size()));
    }
    /** The last picture of one underlying, or null when it is older than a minute and a half or was not looked at. */
    public Row row(String key, Instant now) {
        var s = snap; if (s == null || s.at().plusSeconds(90).isBefore(now)) return null;
        return known.get(key);
    }

    /** Rebuild entry evidence from current futures data, not the dashboard snapshot. */
    public Map<String,Double> deltaWindows(String key, Instant now) {
        var out = new LinkedHashMap<String,Double>();
        String future = nse.futures().get(key);
        for (int seconds : new int[]{15,30,60,180,300,900}) {
            Double value = tracker.recentSeconds(future, seconds, now);
            if (value != null) out.put("delta"+seconds+"s", value);
        }
        return out;
    }
    /** delta5 = buyers minus sellers over five minutes. A problem always comes with no signs at all: what is not known never counts for or against a trade. */
    public record EntryFlow(FlowSigns.Flow flow, Double recentDelta, String problem, Double delta5, FlowTracker.Quality quality, FlowSigns.Flow rolling, Double session, String seen, String need) {
        public EntryFlow(FlowSigns.Flow flow, Double recentDelta, String problem) { this(flow, recentDelta, problem, null, null); }
        public EntryFlow(FlowSigns.Flow flow, Double recentDelta, String problem, Double delta5, FlowTracker.Quality quality) { this(flow, recentDelta, problem, delta5, quality, null, null, null, null); }
        /** Fresh trades only up to this age. Missing data stays missing; nothing becomes better by a smaller limit. */
        public EntryFlow within(int seconds) {
            if (problem != null && !"STALE_TRADES".equals(problem) || quality == null) return this; Long a = quality.tradeAge(); if (a != null && a <= seconds) return this;
            return no("STALE_TRADES", quality, a == null ? "no trade with a known side" : "last known trade " + a + " s ago", "at most " + seconds + " s");
        }
        static EntryFlow no(String problem, FlowTracker.Quality q, String seen, String need) { return new EntryFlow(null, null, problem, null, q, null, null, seen, need); }
        static EntryFlow no(String problem, FlowTracker.Quality q) {
            if (q == null) return no(problem, null, "none", null); String s = null, n = null;
            switch (problem) {
                case "WARMING_UP", "RECOVERING" -> { s = q.warmSeconds() + " s of prices"; n = FlowTracker.WARM_SECONDS + " s"; }
                case "LOW_RECENT_VOLUME" -> { s = Math.round(q.volume()) + " traded"; n = Math.round(Math.ceil(q.needVolume())) + ""; }
                case "FEW_SAMPLES" -> { s = q.samples() + " trades seen"; n = FlowTracker.MIN_SAMPLES + ""; }
                case "LOW_CLASSIFICATION" -> { s = Math.round((q.classified() == null ? 0 : q.classified()) * 100) + "% with a known side"; n = Math.round(FlowTracker.MIN_CLASSIFIED * 100) + "%"; }
                case "STALE_TRADES" -> { s = q.tradeAge() == null ? "no trade with a known side" : "last known trade " + q.tradeAge() + " s ago"; n = "at most " + q.maxTradeAge() + " s"; }
                case "STALE_FEED", "QUIET_FEED" -> { s = "last update " + q.ageSeconds() + " s ago"; n = "at most " + FlowTracker.FRESH_SECONDS + " s"; }
                default -> { }
            }
            return no(problem, q, s, n);
        }
    }
    /** The candles of the last half hour are judged, not the whole day: a quiet spell or one missing minute in the morning says nothing about now. */
    static final int CANDLES = 30;
    public EntryFlow entryFlow(String key, Instant asked) { var e = evidence(key, asked); return e.within(tracker.tradeLimit()); }
    /** The same moment for every rule: only the age of the last known trade is left open up to the widest limit, and each rule then applies its own (EntryFlow.within). */
    public EntryFlow evidence(String key, Instant asked) {
        String f = nse.futures().get(key);
        if (f == null) return EntryFlow.no("NO_FUTURE", null);
        var t = ticks.latest(f); var b = ticks.book(f); Instant now = FlowTracker.newest(asked, t == null ? null : t.receivedTime(), b == null ? null : b.at()); var s = tracker.stats(f, now); var q = tracker.quality(f, now, Math.max(FlowRule.WIDEST, tracker.tradeLimit()));
        if (tracker.isDown()) return EntryFlow.no("LINE_DOWN", q, "the price line is down", "connected");
        if (t == null || t.ltp().signum() <= 0) return EntryFlow.no("NO_FEED", q);
        if (!freshAt(t.receivedTime(), now, 10)) return EntryFlow.no(tracker.alive(now) ? "QUIET_FUTURE" : "STALE_FUTURE", q, "last price " + age(t.receivedTime(), now) + " s ago", "at most 10 s");
        if (b == null || !freshAt(b.at(), now, 10)) return EntryFlow.no("STALE_BOOK", q, b == null ? "no order book" : "order book " + age(b.at(), now) + " s old", "at most 10 s");
        if (s == null || !q.ready()) return EntryFlow.no(q.problem() == null ? "NO_FEED" : q.problem(), q);
        if (!s.usable()) return EntryFlow.no("FEW_SAMPLES", q);
        var p = data.get(f, true, 25); // never waits: what is stored now, and newer candles are fetched beside it
        if (p == null) return EntryFlow.no("NO_FUTURE_CANDLES", q);
        var bars = quietMinutes(Candles.forDay(p.minutes(), Candles.day(now)).stream().filter(x -> !x.time().plusSeconds(60).isAfter(now)).toList(), p.intraday(), now);
        if (bars.isEmpty() || !freshAt(bars.get(bars.size()-1).time().plusSeconds(60), now, 120)) return EntryFlow.no("STALE_FUTURE_CANDLES", q, bars.isEmpty() ? "no candle" : "last candle " + age(bars.get(bars.size() - 1).time().plusSeconds(60), now) + " s old", "at most 120 s");
        String quality = com.marketai.signal.MarketDataQualityGuard.problem(bars.subList(Math.max(0, bars.size() - CANDLES), bars.size()), true);
        if (quality != null) return EntryFlow.no(quality, q, Math.min(CANDLES, bars.size()) + " candles looked at", "20 good ones without a hole");
        double price = t.ltp().doubleValue(); Double poc = busiest(p, now); var in = input(price, b, s, s.observed(), poc);
        // the same five signs, with buying and selling of the last five minutes instead of the whole time the app has watched
        var roll = new FlowSigns.Input(price, in.vwap(), in.poc(), q.buy() + q.sell() > 0 ? q.buy() / (q.buy() + q.sell()) * 100 : null, q.buy() + q.sell() > 0 ? q.buy() - q.sell() : null, q.volume(), in.imbalance());
        return new EntryFlow(FlowSigns.read(in), tracker.recent(f, 1, now), null, tracker.recent(f, 5, now), q, FlowSigns.read(roll), s.buy() + s.sell() > 0 ? s.delta() / (s.buy() + s.sell()) : null, null, null);
    }
    /** A minute without a single trade has no candle at all. Up to three in a row are filled in as quiet minutes (no volume, last price), so the check below judges them as quiet and not as lost data. Longer holes stay holes. */
    static List<Ohlcv> quietMinutes(List<Ohlcv> bars, Instant loaded, Instant now) {
        var out = new ArrayList<Ohlcv>(); for (var b : bars) { if (!out.isEmpty()) quiet(out, b.time()); out.add(b); }
        if (!out.isEmpty() && !loaded.plusSeconds(60).isBefore(now)) quiet(out, Instant.ofEpochSecond(Math.min(loaded.getEpochSecond() - 15, now.getEpochSecond()) / 60 * 60)); // the last minutes too, when the candles were asked for after them
        return out;
    }
    private static void quiet(List<Ohlcv> out, Instant until) {
        var last = out.get(out.size() - 1); long gap = java.time.Duration.between(last.time(), until).getSeconds() / 60 - 1; if (gap < 1 || gap > 3) return;
        for (int i = 1; i <= gap; i++) out.add(new Ohlcv(last.time().plusSeconds(60L * i), last.close(), last.close(), last.close(), last.close(), 0, last.oi()));
    }
    /** For the screen: what is known about each index future right now, and what is still missing. */
    public List<Map<String, Object>> quality(Instant now) {
        var out = new ArrayList<Map<String, Object>>(); Map<String, String> futures; try { futures = nse.futures(); } catch (RuntimeException e) { futures = Map.of(); }
        for (String k : indexKeys) {
            var m = new LinkedHashMap<String, Object>(); String f = futures.get(k); var t = f == null ? null : ticks.latest(f); var b = f == null ? null : ticks.book(f); var q = tracker.quality(f, now); var p = f == null ? null : data.peek(f); var bars = p == null ? List.<Ohlcv>of() : Candles.forDay(p.minutes(), Candles.day(now)); EntryFlow e = null; try { e = entryFlow(k, now); } catch (RuntimeException ignored) { }
            m.put("key", k); m.put("symbol", k.contains("Bank") ? "BANKNIFTY" : k.contains("Nifty") ? "NIFTY" : k.contains("SENSEX") ? "SENSEX" : k); m.put("future", f != null); m.put("problem", e == null ? "NO_FUTURE" : e.problem());
            m.put("priceAge", t == null ? null : age(t.receivedTime(), now)); m.put("bookAge", b == null ? null : age(b.at(), now)); m.put("candleAge", bars.isEmpty() ? null : age(bars.get(bars.size() - 1).time().plusSeconds(60), now)); m.put("dayVolume", t == null ? null : t.volume());
            m.put("classified", q.classified()); m.put("needClassified", FlowTracker.MIN_CLASSIFIED); m.put("session", q.session()); m.put("samples", q.samples()); m.put("needSamples", FlowTracker.MIN_SAMPLES); m.put("volume", q.volume()); m.put("needVolume", q.needVolume()); m.put("warm", q.warmUp()); m.put("warmSeconds", q.warmSeconds()); m.put("needWarm", FlowTracker.WARM_SECONDS);
            if (e != null && e.flow() != null) { var x = e.flow(); m.put("up", x.up()); m.put("down", x.down()); m.put("undecided", x.n() - x.up() - x.down()); m.put("missing", FlowScalper.SIGNS - x.n()); m.put("delta1m", e.recentDelta()); m.put("delta5m", e.delta5()); if (e.rolling() != null) { m.put("rollUp", e.rolling().up()); m.put("rollDown", e.rolling().down()); } } else m.put("missing", FlowScalper.SIGNS);
            var st = tracker.stats(f, now); m.put("health", health.view(k, now)); m.put("tradeAge", q.tradeAge()); m.put("needTradeAge", q.maxTradeAge()); m.put("recovering", q.recovering()); m.put("rolling", q.rolling()); m.put("pressure", st == null || !(st.buy() + st.sell() > 0) ? null : st.delta() / (st.buy() + st.sell())); m.put("missed", st == null ? null : st.missed()); m.put("seen", e == null ? null : e.seen()); m.put("need", e == null ? null : e.need());
            out.add(m);
        }
        return out;
    }
    private final FutureHealth health = new FutureHealth();
    /** One look at the stream of every index future (every few seconds). Candles are asked for on the other way as soon as a stream is silent for more than a moment. */
    public void watchFutures(Instant now) {
        Map<String, String> futures; try { futures = nse.futures(); } catch (RuntimeException e) { futures = Map.of(); } var since = ticks.line().since();
        for (String k : indexKeys) {
            String f = futures.get(k); var t = f == null ? null : ticks.latest(f); Instant at = t == null ? f == null ? null : tracker.lastAt(f) : t.receivedTime(); boolean silent = f != null && (at == null || at.plusSeconds(15).isBefore(now));
            var p = silent ? data.get(f, true, 20) : null; var bars = p == null ? List.<Ohlcv>of() : Candles.forDay(p.minutes(), Candles.day(now)); if (health.look(k, f, at, since, ticks.line().up() && tracker.alive(now), bars, now)) tracker.contractLost(f);
        }
    }
    public List<String> futuresToAsk(Instant now) { return health.toAsk(now); }
    public void futureAsked(String future, boolean sent, Instant now) { health.asked(future, sent, now); }
    public int tradeLimit() { return tracker.tradeLimit(); }
    public String settings() { return tracker.settings() + ", candles " + CANDLES; }
    /** The price line: what the connection says, and the last break that made the running numbers start again. */
    public Map<String, Object> feed(Instant now) { var m = new LinkedHashMap<>(ticks.line().view()); m.put("break", tracker.line(now)); return m; }
    private static long age(Instant at, Instant now) { return Math.max(0, java.time.Duration.between(at, now).getSeconds()); }
    static boolean freshAt(Instant at, Instant now, long seconds) { return at != null && !at.isAfter(now) && !at.plusSeconds(seconds).isBefore(now); }

    @Scheduled(scheduler = "agents", initialDelay = 90_000, fixedDelay = 15_000)
    public void refresh() {
        try { var now = Instant.now(); if (Candles.isSession(now)) record.add(look(now).ideas(), now); if (paths != null) { var m = new HashMap<String, Double>(); known.values().forEach(r -> { if (!r.index()) m.put(r.symbol(), r.changePct()); }); paths.add(m, now); } } catch (RuntimeException ignored) { }
    }

    Snap look(Instant now) {
        int minute = Candles.minuteOfDay(now); budget = 2;
        var futures = nse.futures(); var symbols = new TreeMap<String, String>();
        for (var c : nse.catalog()) symbols.putIfAbsent(c.underlying(), c.symbol());
        var indexFutures = new ArrayList<String>(); for (String k : indexKeys) if (futures.containsKey(k)) indexFutures.add(futures.get(k));
        tracker.futures(indexFutures);

        // 1. every stock from the live feed alone
        record Raw(String key, String symbol, double price, double change, Double vwapPct, Double buy, Double money, Double book, FlowSigns.Flow flow, double seen) {}
        var raw = new ArrayList<Raw>(); int up = 0, down = 0; Instant since = null;
        for (var e : symbols.entrySet()) {
            if (e.getKey().contains("_INDEX|")) continue;
            var t = ticks.latest(e.getKey()); var b = ticks.book(e.getKey());
            if (t == null || t.ltp().signum() <= 0 || t.receivedTime().plusSeconds(180).isBefore(now)) continue;
            double px = t.ltp().doubleValue(), change = b != null && b.previousClose() > 0 ? (px / b.previousClose() - 1) * 100 : 0;
            if (change > 0) up++; else if (change < 0) down++;
            var s = tracker.stats(e.getKey(), now);
            if (s != null && s.since() != null && (since == null || s.since().isBefore(since))) since = s.since();
            var in = input(px, b, s, t.volume(), null);
            raw.add(new Raw(e.getKey(), e.getValue(), px, change, in.vwap() == null ? null : (px / in.vwap() - 1) * 100, in.buyPct(), in.delta() == null ? null : in.delta() * px / 1e7, in.imbalance(), FlowSigns.read(in), s == null ? 0 : s.seenShare()));
        }
        double tBuy = FlowSigns.strongTenth(raw.stream().map(r -> r.buy() == null ? null : r.buy() - 50).filter(Objects::nonNull).toList(), 5), tMoney = FlowSigns.strongTenth(raw.stream().map(Raw::money).filter(Objects::nonNull).toList(), 0.5),
                tBook = FlowSigns.strongTenth(raw.stream().map(Raw::book).filter(Objects::nonNull).toList(), 10), tVwap = FlowSigns.strongTenth(raw.stream().map(Raw::vwapPct).filter(Objects::nonNull).toList(), 0.25);
        var rows = new ArrayList<Row>(); var sideOf = new HashMap<String, Integer>();
        for (var r : raw) {
            rows.add(new Row(r.key(), r.symbol(), false, r.price(), r.change(), r.vwapPct(), r.buy(), r.book(), r.flow(), FlowSigns.strength(r.flow(), r.buy(), r.money(), r.book(), r.vwapPct(), tBuy, tMoney, tBook, tVwap), r.seen(), null, null, null, List.of(), 0));
            sideOf.put(r.symbol(), r.flow().n() == 0 ? Integer.valueOf((int) Math.signum(r.change())) : Integer.valueOf(r.flow().side()));
        }
        // 2. candles, zones and open interest only for the strongest few on each side, to stay far below Upstox's request limits
        var buyers = detail(top(rows, 1), futures, now, minute); var sellers = detail(top(rows, -1), futures, now, minute);

        // 3. the indices, from their futures
        var indices = new ArrayList<Row>();
        for (String k : indexKeys) {
            var it = ticks.latest(k); if (it == null || it.ltp().signum() <= 0 || it.receivedTime().plusSeconds(60).isBefore(now)) continue;
            double px = it.ltp().doubleValue(); String f = futures.get(k); var ft = f == null ? null : ticks.latest(f); var b = f == null ? null : ticks.book(f); var s = f == null ? null : tracker.stats(f, now);
            boolean live = ft != null && ft.ltp().signum() > 0 && !ft.receivedTime().plusSeconds(60).isBefore(now);
            var in = live ? input(ft.ltp().doubleValue(), b, s, ft.volume(), busiest(pack(f, 60, now), now)) : null;
            var flow = in == null ? new FlowSigns.Flow(0, 0, 0, List.of()) : FlowSigns.read(in);
            Double vwapPct = in == null || in.vwap() == null ? null : (in.price() / in.vwap() - 1) * 100;
            var candles = pack(k, 30, now); var bars = threeMinutes(candles, now); barsOf.put(k, bars);
            Double prev = previousClose(candles, now); double change = prev == null ? 0 : (px / prev - 1) * 100;
            var sides = heavy.get(k).stream().map(sideOf::get).filter(Objects::nonNull).toList();
            Double heavyUp = sides.size() < 3 ? null : sides.stream().mapToInt(x -> x).average().orElse(0); // -1 all sellers ... 1 all buyers
            var oi = positions(f == null ? null : pack(f, 60, now), change, now);
            indices.add(new Row(k, symbols.getOrDefault(k, k), true, px, change, vwapPct, in == null ? null : in.buyPct(), in == null ? null : in.imbalance(), flow, 0, s == null ? 0 : s.seenShare(), oi.change(), oi.label(), heavyUp,
                    Zones.find(bars, px, vwapPct == null ? null : px / (1 + vwapPct / 100), minute), bars.isEmpty() ? 0 : Zones.averageRange(bars, bars.size())));
        }
        var map = new HashMap<String, Row>(); rows.forEach(r -> map.put(r.key(), r)); for (var l : List.of(buyers, sellers, indices)) l.forEach(r -> map.put(r.key(), r)); known = Map.copyOf(map);
        return snap = new Snap(now, List.copyOf(indices), buyers, sellers, rows.size(), up, down, ideas(buyers, sellers, now, minute), since);
    }

    /** The strongest names on one side, by signs that agree, then strength. */
    static List<Row> top(List<Row> rows, int side) {
        return rows.stream().filter(r -> r.flow().side() == side && r.flow().n() >= 3 && r.flow().agree() >= 3).sorted(Comparator.comparingInt((Row r) -> -r.flow().agree()).thenComparingInt(r -> -r.strength())).limit(DETAIL).toList();
    }

    private List<Row> detail(List<Row> rows, Map<String, String> futures, Instant now, int minute) {
        var out = new ArrayList<Row>();
        for (var r : rows) {
            var p = stockPack(r.key(), now); var bars = threeMinutes(p, now); barsOf.put(r.key(), bars); double vwap = r.vwapPct() == null ? 0 : r.price() / (1 + r.vwapPct() / 100);
            var poc = busiest(p, now); var flow = r.flow();
            if (poc != null && flow.signs().stream().noneMatch(s -> s.name().equals("busiest price"))) { // the live feed saw too little of the day; the candles have all of it
                var signs = new ArrayList<>(flow.signs()); int d = Math.abs(r.price() / poc - 1) * 100 <= FlowSigns.PRICE_BAND ? 0 : r.price() > poc ? 1 : -1; signs.add(new FlowSigns.Sign("busiest price", d));
                flow = new FlowSigns.Flow(Integer.compare(flow.up() + (d > 0 ? 1 : 0), flow.down() + (d < 0 ? 1 : 0)), flow.up() + (d > 0 ? 1 : 0), flow.down() + (d < 0 ? 1 : 0), List.copyOf(signs));
            }
            String f = futures.get(r.key()); var oi = positions(f == null ? null : stockPack(f, now), r.changePct(), now);
            out.add(new Row(r.key(), r.symbol(), false, r.price(), r.changePct(), r.vwapPct(), r.buyPct(), r.imbalance(), flow, r.strength(), r.seen(), oi.change(), oi.label(), null,
                    Zones.find(bars, r.price(), vwap > 0 ? vwap : null, minute), bars.isEmpty() ? 0 : Zones.averageRange(bars, bars.size())));
        }
        return List.copyOf(out);
    }

    /** Strong for at least a minute, near a good zone on the same side, in the hours the test found to work. */
    private List<Idea> ideas(List<Row> buyers, List<Row> sellers, Instant now, int minute) {
        var out = new ArrayList<Idea>(); var strong = new HashSet<String>();
        for (var l : List.of(buyers, sellers)) for (var r : l) {
            if (r.flow().agree() < MIN_AGREE || r.strength() < MIN_STRENGTH || r.flow().side() == 0) continue;
            String id = r.key() + "|" + r.flow().side(); strong.add(id); var first = strongSince.computeIfAbsent(id, k -> now);
            var idea = first.plusSeconds(HOLD_SECONDS).isAfter(now) ? null : idea(r, minute, now);
            if (idea != null) out.add(idea);
        }
        strongSince.keySet().retainAll(strong);
        return List.copyOf(out);
    }

    static Idea idea(Row r, int minute, Instant now) {
        if (minute < FROM || minute >= TO || r.atr() <= 0) return null;
        var z = r.zone(); boolean buy = r.flow().side() > 0;
        if (z == null || z.quality() < MIN_QUALITY || z.distance(r.price()) > r.price() * NEAR / 100) return null;
        double stop = buy ? z.low() - 0.5 * r.atr() : z.high() + 0.5 * r.atr(), risk = Math.abs(r.price() - stop);
        if (risk < r.price() * 0.001 || risk > r.price() * 0.012) return null;
        String why = r.flow().agree() + " of " + r.flow().n() + " signs show " + (buy ? "buyers" : "sellers") + " in control, and price is " + (z.distance(r.price()) == 0 ? "inside" : "near") + " a " + (buy ? "buy" : "sell") + " zone";
        return new Idea(r.key(), r.symbol(), buy, r.price(), z.low(), z.high(), stop, r.price() + (buy ? 1.5 : -1.5) * risk, r.flow().agree(), r.flow().n(), r.strength(), z.quality(), why, now);
    }

    // ------------------------------------------------------------------ pieces
    /** poc from candles when given, otherwise from the feed once it saw at least half of the day's volume. */
    private static FlowSigns.Input input(double price, MarketTickService.Book b, FlowTracker.Stats s, double volume, Double poc) {
        boolean ok = s != null && s.usable(); double both = b == null ? 0 : b.buyers() + b.sellers();
        return new FlowSigns.Input(price, b == null || !(b.average() > 0) ? null : b.average(), poc != null ? poc : s != null && s.seenShare() >= 0.5 ? s.poc() : null, ok ? s.buyPct() : null, ok ? s.delta() : null, volume, both > 0 ? (b.buyers() - b.sellers()) / both * 100 : null);
    }

    private AuditData.Pack pack(String key, int age, Instant now) { try { return data.get(key, true, age); } catch (RuntimeException e) { return null; } }

    private int budget;
    /** Shares are refreshed every five minutes and only two at a time, so the strategy's own candle requests never wait behind them. */
    private AuditData.Pack stockPack(String key, Instant now) {
        var p = data.peek(key); boolean old = p == null || p.intraday().plusSeconds(300).isBefore(now);
        if (old && budget > 0) { budget--; pack(key, 300, now); }
        return p == null || p.intraday().plusSeconds(900).isBefore(now) ? null : p;
    }

    static List<Ohlcv> threeMinutes(AuditData.Pack p, Instant now) { return p == null ? List.of() : Candles.aggregate(Candles.forDay(p.minutes(), Candles.day(now)), 3, now); }

    static Double previousClose(AuditData.Pack p, Instant now) {
        if (p == null) return null; var d = Candles.before(p.daily(), Candles.day(now));
        return d.isEmpty() ? null : d.get(d.size() - 1).close();
    }

    /** The price at which most was traded today, from the 1-minute candles (each candle's volume spread evenly over its range), or null. */
    static Double busiest(AuditData.Pack p, Instant now) {
        if (p == null) return null; var bars = Candles.forDay(p.minutes(), Candles.day(now)).stream().filter(b -> b.volume() > 0).toList();
        if (bars.size() < 5) return null;
        double lo = 1e18, hi = -1e18; for (var b : bars) { lo = Math.min(lo, b.low()); hi = Math.max(hi, b.high()); }
        if (!(hi > lo)) return lo;
        double[] v = new double[60]; double w = (hi - lo) / v.length;
        for (var b : bars) {
            int from = (int) Math.min(v.length - 1, (b.low() - lo) / w), to = (int) Math.min(v.length - 1, (b.high() - lo) / w);
            for (int i = from; i <= to; i++) { double a = Math.max(b.low(), lo + i * w), z = Math.min(b.high(), lo + (i + 1) * w); v[i] += b.volume() * (b.high() > b.low() ? Math.max(0, z - a) / (b.high() - b.low()) : from == i ? 1 : 0); }
        }
        int best = 0; for (int i = 1; i < v.length; i++) if (v[i] > v[best]) best = i;
        return lo + (best + 0.5) * w;
    }

    record Positions(Double change, String label) {}
    /** Are new positions being opened or old ones closed? Open interest of the future now against yesterday's close, read together with the price. */
    static Positions positions(AuditData.Pack future, double priceChange, Instant now) {
        if (future == null) return new Positions(null, null);
        var day = Candles.day(now); var d = Candles.before(future.daily(), day); var m = Candles.forDay(future.minutes(), day);
        double before = d.isEmpty() ? 0 : d.get(d.size() - 1).oi(), nowOi = 0; for (var b : m) if (b.oi() > 0) nowOi = b.oi();
        if (!(before > 0) || !(nowOi > 0)) return new Positions(null, null);
        double ch = (nowOi / before - 1) * 100;
        return new Positions(ch, ch >= 0 ? priceChange >= 0 ? "New buyers" : "New sellers" : priceChange >= 0 ? "Sellers leaving" : "Buyers leaving");
    }

    // ------------------------------------------------------------------ for the scalper and the suggestions
    /** The facts a scalp is recorded with. Signs: plus = on the trade's side. range1 = a normal 1-minute candle. Missing ones are left out. */
    public Map<String, Double> scalpFacts(String key, boolean put, double spot, double range1, String optionKey, Instant now) {
        var m = new LinkedHashMap<String, Double>(); var r = row(key, now); int s = put ? -1 : 1;
        var own = tracker.stats(optionKey, now); if (own != null && own.usable()) m.put("optionBuyPct", own.buyPct());
        if (r == null) return m;
        if (r.flow().n() >= 3) m.put("flowAgree", r.flow().share(!put));
        if (r.buyPct() != null) m.put("futBuyEdge", s * (r.buyPct() - 50));
        if (r.vwapPct() != null) m.put("futVwapPct", s * r.vwapPct());
        if (r.imbalance() != null) m.put("futBook", s * r.imbalance());
        if (r.heavyUp() != null) m.put("heavyAgree", s * r.heavyUp());
        Double five = tracker.recent(nse.futures().get(key), 5, now); if (five != null) m.put("futDelta5m", s * five);
        if (range1 > 0) {
            var behind = Zones.nearest(r.zones(), !put, spot, 30 * range1); var ahead = Zones.nearest(r.zones(), put, spot, 30 * range1);
            if (behind != null) { m.put("zoneBehind", behind.distance(spot) / range1); m.put("zoneQuality", (double) behind.quality()); }
            if (ahead != null) m.put("zoneAhead", ahead.distance(spot) / range1);
        }
        return m;
    }

    /** One plain sentence for a suggestion, or "" when nothing is known. */
    public String sentence(String key, boolean up, Instant now) {
        var r = row(key, now); if (r == null || r.flow().n() < 3) return "";
        int with = up ? r.flow().up() : r.flow().down(), against = up ? r.flow().down() : r.flow().up();
        var z = Zones.nearest(r.zones(), up, r.price(), r.price() * 0.005); var wall = Zones.nearest(r.zones(), !up, r.price(), r.price() * 0.003);
        return "Order flow: " + with + " of " + r.flow().n() + " signs agree" + (against > with ? ", more point the other way" : "")
                + (z == null ? "" : String.format(Locale.ROOT, "; %s zone %.2f-%.2f %s", up ? "buy" : "sell", z.low(), z.high(), z.distance(r.price()) == 0 ? "here" : "close by"))
                + (wall == null ? "" : String.format(Locale.ROOT, "; careful, %s zone %.2f-%.2f is in the way", up ? "sell" : "buy", wall.low(), wall.high()));
    }
}
