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
    public record EntryFlow(FlowSigns.Flow flow, Double recentDelta, String problem) {}
    public EntryFlow entryFlow(String key, Instant now) {
        String f = nse.futures().get(key);
        if (f == null) return new EntryFlow(null, null, "NO_FUTURE");
        var t = ticks.latest(f); var b = ticks.book(f); var s = tracker.stats(f, now);
        if (t == null || t.ltp().signum() <= 0 || !freshAt(t.receivedTime(), now, 10)) return new EntryFlow(null, null, "STALE_FUTURE");
        if (b == null || !freshAt(b.at(), now, 10)) return new EntryFlow(null, null, "STALE_BOOK");
        if (s == null || !s.usable() || s.known() < .5 || !tracker.fresh(f, now, 10)) return new EntryFlow(null, null, "INSUFFICIENT_CVD");
        var p = data.peek(f);
        if (p == null) return new EntryFlow(null, null, "NO_FUTURE_CANDLES");
        var bars = Candles.forDay(p.minutes(), Candles.day(now)).stream().filter(x -> !x.time().plusSeconds(60).isAfter(now)).toList();
        if (bars.isEmpty() || !freshAt(bars.get(bars.size()-1).time().plusSeconds(60), now, 120)) return new EntryFlow(null, null, "STALE_FUTURE_CANDLES");
        String quality = com.marketai.signal.MarketDataQualityGuard.problem(bars, true);
        if (quality != null) return new EntryFlow(null, null, quality);
        return new EntryFlow(FlowSigns.read(input(t.ltp().doubleValue(), b, s, t.volume(), busiest(p, now))), tracker.recent(f, 1, now), null);
    }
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
