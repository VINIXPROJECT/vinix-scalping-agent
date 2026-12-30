package com.marketai.commodity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.ai.LocalLearning;
import com.marketai.audit.Ohlcv;
import com.marketai.domain.MarketTick;
import com.marketai.notice.Notices;
import com.marketai.phase4.NoJournal;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;

import java.math.BigDecimal;
import java.nio.file.*;
import java.time.*;
import java.util.*;

import static com.marketai.commodity.CommodityTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** The strategy lab: configurations, indicators, market types, fills, money rules, exits, the desk, the test on past prices, learning and the live line. */
class LabTest {
    static final CommoditySpec CRUDE = CommoditySpec.of("CRUDE"), GAS = CommoditySpec.of("NATGAS"), GOLD = CommoditySpec.of("GOLD");
    static final class Memory extends NoJournal { final Map<String, Object> m = new HashMap<>(); @Override public void save(String id, Object v) { m.put(id, v); } @SuppressWarnings("unchecked") @Override public <X> Optional<X> load(String id, Class<X> t) { return Optional.ofNullable((X) m.get(id)); } }
    static CommodityConfig config() { var k = new CommodityConfig(); k.globalWindow = "off"; k.maxRisk = 9000; k.dailyLoss = 30_000; return k; }
    static LabConfig lab() { var c = new LabConfig(); c.openRisk = 20_000; c.capital = 2_000_000; return c; }
    /** Settings from a list, whatever else Spring's Environment asks for. */
    static Environment settings(Map<String, String> m) { return (Environment) java.lang.reflect.Proxy.newProxyInstance(Environment.class.getClassLoader(), new Class<?>[]{Environment.class}, (p, method, a) -> method.getName().equals("getProperty") ? m.getOrDefault((String) a[0], a.length > 1 && a[1] instanceof String d ? d : null) : null); }
    static InventoryWatch reports(CommodityConfig k) { return new InventoryWatch(k, u -> ""); }

    /* ---------- configurations ---------- */

    @Test void everyConfigurationHasItsOwnReadableId() {
        var l = Plan.standard(); assertEquals(Family.values().length * 12, l.size()); assertEquals(l.size(), (int) l.stream().map(Plan::id).distinct().count()); for (var p : l) assertEquals(p, Plan.parse(p.id()));
        assertTrue(l.stream().anyMatch(p -> p.id().equals("ema50-cross.BUY.15m.3R") && p.family().baseline && !p.regime())); assertTrue(l.stream().anyMatch(p -> p.id().equals("ema-fib.SELL.5m.1.5R"))); assertEquals(-1, Plan.parse("vwap.SELL.5m.1.5R").side());
        var x = Plan.parse("ema20-pullback.BUY.5m.2R+stop=atr+trail=swing+be=1+hold=30+exit=vwap+net=1.2+regime=off+flow=on"); assertEquals("atr", x.stop()); assertEquals("swing", x.trail()); assertEquals(1, x.breakEvenR(), 1e-9); assertEquals(30, x.holdMinutes()); assertEquals("vwap", x.exit()); assertEquals(1.2, x.minNetR(), 1e-9); assertFalse(x.regime()); assertTrue(x.flow());
    }
    @Test void aWrongConfigurationIsRefusedAndNeverReplaced() {
        for (var bad : List.of("", "magic.BUY.5m.2R", "vwap.HOLD.5m.2R", "vwap.BUY.7m.2R", "vwap.BUY.5m.4R", "vwap.BUY.5m.2R+stop=far", "vwap.BUY.5m.2R+colour=red", "vwap.BUY.5m.2R+hold=0", "vwap.BUY.5m.2R+be=1+be=2", "vwap.BUY.5m.2R+ema=20", "vwap")) assertThrows(IllegalArgumentException.class, () -> Plan.parse(bad));
        var set = Map.of("commodity.lab.extra", "vwap.BUY.5m.2R+stop=atr, wonder.BUY.5m.2R", "commodity.lab.switched-off", "orb, nothing-like-it", "commodity.lab.capital", "lots", "commodity.lab.crude.max-spread-pct", "0.05", "commodity.lab.live-feed", "maybe");
        var c = new LabConfig(settings(set));
        assertTrue(c.plans.stream().anyMatch(p -> p.id().equals("vwap.BUY.5m.2R+stop=atr"))); assertTrue(c.plans.stream().noneMatch(p -> p.id().contains("wonder"))); assertEquals(12, c.off.size()); assertEquals(4, c.problems.size(), c.problems.toString()); assertEquals(500_000, c.capital, 1e-9); assertEquals(0.05, c.tune.get("CRUDE").maxSpreadPct, 1e-9); assertFalse(c.feed, "a wrong switch is off, not on");
        var k = new CommodityConfig(); k.strategy = "ema-magic"; var d = CommodityTest.desk("ema-magic"); assertTrue(d.desk().gates(CRUDE, d.desk().live("CRUDE"), T).stream().anyMatch(x -> x.name().equals("Strategy setting") && !x.passed()), "the main strategy too");
    }

    /* ---------- strategies and indicators ---------- */

    @Test void everyFamilyWorksBothWaysAndNeverLooksAhead() {
        var k = config(); k.longRetest = true; var seen = new EnumMap<Family, Integer>(Family.class); var flat = new CommoditySpec("CRUDE", "", List.of(), 100, 1, "", "", "");
        for (long seed = 1; seed <= 5; seed++) {
            var a = days(seed, 14, 5000, 1); var t = new Tech(a, 5, 30); var m = new Tech(upsideDown(a, 10_000), 5, 30); int half = a.size() / 2; var h = new Tech(a.subList(0, half), 5, 30);
            for (var f : Family.values()) for (int i = 130; i < t.n; i++) {
                var flow = f.live() ? new FlowView(new HashMap<>(Map.of("1m", i % 3 == 0 ? 0.4 : 0.0, "5m", 0.3)), 0.2, 0.8, null, null, null, null, T) : null; var u = f.look(t, i, 1, k, flat, flow); var v = f.look(m, i, -1, k, flat, flow == null ? null : flow.of(-1));
                assertEquals(u == null, v == null, f + " candle " + i); if (i < half) { var w = f.look(h, i, 1, k, flat, flow); assertEquals(u == null ? null : u.stop(), w == null ? null : w.stop(), f + " must not read later candles"); }
                if (u == null) continue; seen.merge(f, 1, Integer::sum); assertEquals(10_000 - u.stop(), v.stop(), 1.0, f + " stop"); assertEquals(u.origin(), v.origin()); assertTrue(!u.origin().isAfter(t.s.at[i])); if (f != Family.EMA50_CROSS && f != Family.EMA_FIB) assertTrue(u.stop() < u.price(), f + " stop below a buy");
            }
        }
        for (var f : Family.values()) assertTrue(seen.getOrDefault(f, 0) > 0, f + " never gave a signal: " + seen);
    }
    static List<Ohlcv> line(double step, double wave, int n) { var l = new ArrayList<Ohlcv>(); var t = Instant.parse("2026-12-28T03:30:00Z"); double p = 5000; for (int i = 0; i < n; i++) { double c = p + step + wave * (i % 2 == 0 ? 1 : -1); l.add(new Ohlcv(t.plusSeconds(300L * i), p, Math.max(p, c) + 2, Math.min(p, c) - 2, c, 100, 1000)); p = c; } return l; }
    @Test void marketTypes() {
        var up = new Tech(line(3, 0, 170), 5, 30); assertEquals(Regime.TREND_UP, Regime.read(up, 169, 22)); assertEquals(Regime.TREND_DOWN, Regime.read(new Tech(line(-3, 0, 170), 5, 30), 169, 22)); assertEquals(Regime.UNKNOWN, Regime.read(up, 20, 22)); assertEquals(Regime.TREND_DOWN, Regime.TREND_UP.mirror());
        var seen = EnumSet.noneOf(Regime.class); for (long s = 1; s <= 6; s++) { var a = days(s, 14, 5000, 1); var t = new Tech(a, 5, 30); var m = new Tech(upsideDown(a, 10_000), 5, 30); for (int i = 0; i < t.n; i++) { var r = Regime.read(t, i, 22); seen.add(r); assertEquals(r.mirror(), Regime.read(m, i, 22), "candle " + i); } } assertEquals(EnumSet.allOf(Regime.class), seen, "every type happens");
        assertFalse(Family.EMA20_PULLBACK.fits(Regime.SIDEWAYS, 1), "no trend rule in a sideways market"); assertTrue(Family.RANGE.fits(Regime.SIDEWAYS, -1)); assertTrue(Family.EMA20_PULLBACK.fits(Regime.TREND_DOWN, -1)); assertFalse(Family.EMA20_PULLBACK.fits(Regime.TREND_DOWN, 1));
    }
    @Test void biggerCandlesAndTheDay() {
        var a = days(2, 3, 5000, 1); var b = Tech.bigger(a, 15); assertEquals(a.size() / 3, b.size()); assertEquals(a.get(0).open(), b.get(0).open(), 1e-9); assertEquals(a.get(2).close(), b.get(0).close(), 1e-9); assertEquals(a.get(0).volume() + a.get(1).volume() + a.get(2).volume(), b.get(0).volume(), 1e-9);
        var t = new Tech(a, 5, 30); int second = 174; assertEquals(second, t.first[second + 3]); assertEquals((a.get(second).high() + a.get(second).low() + a.get(second).close()) / 3, t.vwap[second], 1e-9, "the average price starts again every day"); assertTrue(Double.isNaN(t.orHigh[second + 2])); assertTrue(t.orHigh[second + 8] >= a.get(second + 5).high());
        assertEquals(-1, t.at(a.get(0).time())); assertEquals(0, t.at(a.get(0).time().plusSeconds(300)), "a candle counts from its end");
    }

    /* ---------- fills and money ---------- */

    static Depth depth(double bid, double ask, double... q) { var b = new ArrayList<Depth.Level>(); var a = new ArrayList<Depth.Level>(); for (int i = 0; i < q.length; i++) { b.add(new Depth.Level(bid - i, q[i])); a.add(new Depth.Level(ask + i, q[i])); } return new Depth(b, a); }
    @Test void theFillUsesTheWaitingOrders() {
        var d = depth(4999, 5001, 1, 2, 5); assertEquals(5001, d.take(1, 1, 1, 2).price(), 1e-9); assertEquals((5001 + 2 * 5002) / 3.0, d.take(1, 3, 1, 2).price(), 1e-9, "average over the levels"); assertEquals((4999 + 2 * 4998) / 3.0, d.take(-1, 3, 1, 2).price(), 1e-9);
        assertNull(d.take(1, 5, 1, 2).price(), "8 lots do not hold twice 5"); assertNull(new Depth(List.of(), d.asks()).take(1, 1, 1, 2).price()); assertNull(depth(5002, 5001, 9, 9).take(1, 1, 1, 2).price(), "crossed prices"); assertNull(new Depth(List.of(new Depth.Level(4999, 1)), d.asks()).take(1, 1, 1, 2).price(), "nobody to sell to afterwards");
        assertNull(new Depth(List.of(new Depth.Level(4999, 5), new Depth.Level(5000, 5)), d.asks()).take(1, 1, 1, 1).price(), "out of order"); assertNull(depth(4999, 5001, 150).take(1, 1, 100, 2).price(), "150 barrels are one and a half lots");
    }
    @Test void lotsOrUnitsIsWorkedOutBeforeAnyTrade() {
        var u = new Depth.Unit(100); assertNull(u.value()); u.see(depth(4999, 5001, 3, 100)); assertEquals(1.0, u.value(), 1e-9, "3 is no whole number of 100-barrel lots"); var w = new Depth.Unit(100); for (int i = 0; i < 5; i++) w.see(depth(4999, 5001, 100, 200, 500)); assertNull(w.value()); for (int i = 0; i < 6; i++) w.see(depth(4999, 5001, 100, 200, 500)); assertEquals(100.0, w.value(), 1e-9); assertEquals(1.0, new Depth.Unit(1).value(), 1e-9);
    }
    static PaperTrade open(String id, int side, double risk, double margin) { var t = new PaperTrade(); t.commodity = id; t.side = side; t.openedAt = T.minusSeconds(600); t.riskInr = risk; t.marginInr = margin; return t; }
    static boolean no(List<Check> l, String name) { return l.stream().anyMatch(c -> c.name().equals(name) && !c.passed()); }
    @Test void capitalMarginAndSharedRisk() {
        var c = new LabConfig(); assertTrue(Account.money(CRUDE, c, List.of(), T, 1, 2500, 300_000).stream().allMatch(Check::passed)); assertTrue(no(Account.money(CRUDE, c, List.of(open("GOLD", 1, 1000, 250_000)), T, 1, 2500, 300_000), "Paper margin"), "margin of open trades is taken");
        assertTrue(no(Account.money(CRUDE, c, List.of(open("GOLD", 1, 2000, 1), open("ZINC", -1, 2000, 1)), T, 1, 2500, 1), "Risk of all open trades")); assertTrue(no(Account.money(CRUDE, c, List.of(open("NATGAS", 1, 500, 1)), T, 1, 500, 1), "Commodities that move together")); assertFalse(no(Account.money(CRUDE, c, List.of(open("NATGAS", -1, 500, 1)), T, 1, 500, 1), "Commodities that move together")); assertFalse(no(Account.money(CRUDE, c, List.of(open("GOLD", 1, 500, 1)), T, 1, 500, 1), "Commodities that move together"));
        var done = open("GOLD", 1, 1000, 400_000); done.closedAt = T.minusSeconds(60); done.status = "CLOSED"; done.netInr = -210_000.0; assertTrue(no(Account.money(CRUDE, c, List.of(done), T, 1, 500, 300_000), "Paper margin"), "losses make the account smaller"); done.closedAt = T.plusSeconds(60); assertTrue(Account.openAt(done, T), "on past prices a trade is open until it closed");
        assertEquals(300_000, Account.margin(CRUDE, c, 7500, null), 1e-6); assertEquals(123_456, Account.margin(CRUDE, c, 7500, 123_456.0), 1e-6); assertEquals(300_000, Account.margin(CRUDE, c, 7500, 23_389_750.0), 1e-6, "the margin of 100 lots is not the margin of one"); assertEquals(300_000, Account.margin(CRUDE, c, 7500, 2_000.0), 1e-6);
        var x = new CommodityData.Contract("CRUDE", "K", "CRUDEOIL", LocalDate.of(2027, 1, 19), 100, 1, null, 100); assertTrue(LabDesk.size(CRUDE, x).passed(), "a price step in paise"); assertFalse(LabDesk.size(CRUDE, new CommodityData.Contract("CRUDE", "K", "C", LocalDate.of(2027, 1, 19), 100, 1, null, 5)).passed()); assertFalse(LabDesk.size(CRUDE, new CommodityData.Contract("CRUDE", "K", "C", LocalDate.of(2027, 1, 19), 100, 1, null)).passed(), "not known counts as no"); assertFalse(LabDesk.size(CRUDE, null).passed());
    }
    @Test void everythingIsAskedAgainAtThePriceThatWasPaid() {
        var k = config(); var c = lab(); int asked = 0; var p = Plan.parse("ema20-pullback.BUY.5m.2R");
        for (long s = 1; s <= 4; s++) { var t = new Tech(days(s, 14, 5000, 1), 5, 30); for (int i = 130; i < t.n; i++) { var u = p.family().look(t, i, 1, k, CRUDE, null); if (u == null) continue; asked++; var x = LabRules.scene(CRUDE, t, null, i, c, null, 20, "NONE"); double a = t.s.atr[i];
            assertTrue(no(LabRules.after(p, u, x, u.price() + 0.8 * a, u.stop(), LabRules.target(p, u.price() + 0.8 * a, u.stop(), CRUDE), k, c), "Price has not run away")); assertTrue(no(LabRules.after(p, u, x, u.stop(), u.stop(), u.stop(), k, c), "Stop after the fill")); assertTrue(no(LabRules.after(p, u, x, u.price() + 5 * a, u.stop(), u.price() + 20 * a, k, c), "Not too far gone after the fill"));
            assertTrue(LabRules.room(x, 1, u.price(), u.stop()) > 0); assertTrue(no(LabRules.before(p, u, LabRules.scene(CRUDE, t, null, i, c, null, 2, "NONE"), u.stop(), k, c), "Days to expiry")); } } assertTrue(asked > 20);
        var strict = Risk.trade(CRUDE, k, 1, 5000, 4985, 5030, 2, 2.5); assertTrue(no(strict, "Net reward against risk")); assertFalse(no(Risk.trade(CRUDE, k, 1, 5000, 4985, 5030, 2, 1.0), "Net reward against risk"));
    }

    /* ---------- exits ---------- */

    static PaperTrade held(int side, double entry, double stop, double target) { var t = trade(side, entry, stop, target); t.commodity = "CRUDE"; t.perPoint = 100; t.riskInr = Math.abs(entry - stop) * 100; t.breakEvenAt = 0.0; t.trail = "none"; return t; }
    @Test void ownExitPlans() {
        var k = config(); var a = days(3, 5, 5000, 1); var t5 = new Tech(a, 5, 30); int i = 300; double c = t5.s.c[i], atr = t5.s.atr[i];
        for (double be : new double[]{1, 1.5, 2}) { var t = held(1, 5000, 4990, 5030); t.breakEvenAt = be; TradeManager.price(t, 5000 + 10 * be - 1, T, k, CRUDE); assertEquals(4990, t.stop, 1e-9); TradeManager.price(t, 5000 + 10 * be, T, k, CRUDE); assertEquals(5000, t.stop, 1e-9, "stop to the entry at " + be); }
        for (int side : new int[]{1, -1}) for (var how : List.of("atr", "swing")) { var t = held(side, c - side * 4 * atr, c - side * 6 * atr, c + side * 20 * atr); t.trail = how; t.best = c + side * atr; double was = t.stop; var ev = new ArrayList<TradeManager.Event>(); TradeManager.bar(t, t5, i, t5.end(i), CRUDE, ev); assertTrue(side * (t.stop - was) >= 0, "never loosened"); if (how.equals("atr")) assertTrue(side * (t.stop - was) > 0 && !ev.isEmpty()); double now = t.stop; t.best = t.entry; TradeManager.bar(t, t5, i, t5.end(i), CRUDE, ev); assertEquals(now, t.stop, 1e-9); }
        for (int m : new int[]{30, 60, 90}) { var t = held(1, c, c - 100, c + 300); t.holdMinutes = m; t.openedAt = t5.end(i).minusSeconds(60L * m); assertEquals("Time limit", TradeManager.bar(t, t5, i, t5.end(i), CRUDE, new ArrayList<>())); t.openedAt = t.openedAt.plusSeconds(60); assertNull(TradeManager.bar(t, t5, i, t5.end(i), CRUDE, new ArrayList<>())); }
        int ema = 0, vwap = 0, mom = 0; for (int j = 200; j < t5.n; j++) for (int side : new int[]{1, -1}) { var t = held(side, 5000, 5000 - side * 4000, 5000 + side * 4000); t.openedAt = t5.s.at[0]; t.exitRule = "ema"; if (TradeManager.bar(t, t5, j, t5.end(j), CRUDE, new ArrayList<>()) != null) { ema++; assertTrue(side * (t5.s.c[j] - t5.e20[j]) < 0); } t.exitRule = "vwap"; if (TradeManager.bar(t, t5, j, t5.end(j), CRUDE, new ArrayList<>()) != null) vwap++; t.exitRule = "momentum"; if (TradeManager.bar(t, t5, j, t5.end(j), CRUDE, new ArrayList<>()) != null) mom++; } assertTrue(ema > 0 && vwap > 0 && mom > 0);
        var g = held(1, 5000, 4990, 5020); TradeManager.candle(g, 5000, 5025, 4989, 5010, T, k, CRUDE); assertEquals("Stop hit", g.exitReason, "both touched in one candle: the stop counts"); assertTrue(g.maeR >= 1);
    }

    /* ---------- the desk ---------- */

    record Bench(LabDesk lab, Tick clock, CommodityDesk main, CommodityConfig k, LabConfig c, Memory memory, InventoryWatch reports) { }
    static Bench bench(Memory mem, LabConfig c) { var k = config(); var clock = new Tick(T); var n = new Notices(new NoJournal()); var w = reports(k); var d = new CommodityDesk(k, new CommodityData(null, null, null), w, new PaperBroker(k), n, null, new NoJournal(), clock); var l = new LabDesk(k, c, new CommodityData(null, null, null), w, d, new CommodityFeed(new Fake(), clock), new CandleArchive(Path.of("target", "no-such-archive")), null, n, mem, clock); l.ready(true); return new Bench(l, clock, d, k, c, mem, w); }
    static CommodityBroker.Quote full(double p, Instant now) { return new CommodityBroker.Quote(p, p - 1, p + 1, 1000, 1000, now, now, 5, 5, depth(p - 1, p + 1, 5, 7, 9)); }
    static final CommodityData.Contract FUT = new CommodityData.Contract("CRUDE", "MCX_FO|1", "CRUDEOIL FUT", LocalDate.of(2027, 1, 19), 100, 1, null, 1);
    static void day(Bench b, Instant t) { var d = t.atZone(MarketHours.IST).toLocalDate(); b.main.hours(new MarketHours.Day(d, d.atTime(9, 0).atZone(MarketHours.IST).toInstant(), d.atTime(23, 55).atZone(MarketHours.IST).toInstant(), true, "")); }
    /** Plays candles until enough trades are open; gives back the number of the last candle. */
    static int play(Bench b, List<Ohlcv> bars, int from, int wanted) {
        var l = b.lab.side("CRUDE"); l.contract = FUT; if (l.unit == null) l.unit = new Depth.Unit(100);
        for (int i = from; i < bars.size(); i++) { var end = bars.get(i).time().plusSeconds(300); b.clock.now = end.plusSeconds(14); day(b, end); if (i % 100 == 0 || i == from) for (var t : List.of("gas", "oil")) b.main.confirmReport(t); var q = full(bars.get(i).close(), b.clock.now); l.unit.see(q.depth()); b.lab.onQuotes(Map.of("MCX_FO|1", q), b.clock.now); for (var o : b.lab.take(CRUDE, l, bars.subList(Math.max(0, i - 900), i + 1), b.clock.now)) b.lab.fill(CRUDE, l, o, q, b.clock.now); if (b.lab.trades().stream().filter(PaperTrade::open).count() >= wanted) return i; } return bars.size() - 1;
    }
    @Test void theLabTradesEveryStrategyOnItsOwnAccount() {
        var b = bench(new Memory(), lab()); var bars = days(5, 16, 5000, 1); play(b, bars, 400, 1000); var all = b.lab.trades(); assertTrue(all.size() > 30, all.size() + " trades"); assertTrue(all.stream().map(t -> t.family).distinct().count() >= 5); assertTrue(all.stream().anyMatch(t -> t.side < 0) && all.stream().anyMatch(t -> t.side > 0)); assertTrue(all.stream().anyMatch(t -> t.frame == 15));
        assertEquals(all.size(), (int) all.stream().map(t -> t.signalKey).distinct().count(), "one idea is one trade");
        for (var t : all) { var p = Plan.parse(t.configId); assertEquals(p.side(), t.side); assertEquals(Plan.VERSION, t.version); assertTrue(t.signalKey.startsWith(t.configId + "|" + Plan.VERSION + "|MCX_FO|1|2027-01-19|"), t.signalKey); assertTrue(t.marginInr > 0 && t.riskInr > 0 && t.facts.keySet().containsAll(LabRules.FEATURES) && t.facts.size() <= LabRules.FEATURES.size() + 2, t.facts.keySet().toString()); assertTrue(t.side * (t.target - t.entry) >= p.targetR() * t.risk - 1); assertTrue(t.side * (t.entry - t.initialStop) > 0); if (!t.open()) { assertNotNull(t.exitQuality); assertEquals(t.netInr / t.riskInr, t.netR, 1e-9); assertEquals(t.grossInr - t.costsInr, t.netInr, 1e-6); } }
        for (var p : b.c.plans) { var l = all.stream().filter(t -> t.configId.equals(p.id())).toList(); for (var t : l) assertEquals(1, (int) l.stream().filter(x -> Account.openAt(x, t.openedAt)).count(), "one open trade per commodity and strategy"); } assertTrue(b.lab.left().size() > 0 && !b.lab.reasons().isEmpty()); assertTrue(b.lab.left().stream().allMatch(x -> !x.checks.isEmpty() && x.checks.stream().noneMatch(Check::passed)));
        assertTrue(b.main.state().trades.isEmpty(), "the main strategy is not touched");
    }
    @Test void aRestartKeepsTradesAndNeverRepeatsOne() {
        var mem = new Memory(); var b = bench(mem, lab()); var bars = days(5, 16, 5000, 1); int at = play(b, bars, 400, 3); b.clock.now = b.clock.now.plusSeconds(10); b.lab.save(); int had = b.lab.trades().size(); assertTrue(had >= 3); var keys = b.lab.trades().stream().map(t -> t.signalKey).toList();
        var again = bench(mem, lab()); assertEquals(had, again.lab.trades().size()); again.lab.ready(false); play(again, bars, at, 1000); assertEquals(had, again.lab.trades().size(), "nothing new until the open trades are checked"); assertTrue(again.lab.gates(CRUDE, again.lab.side("CRUDE"), again.clock.now).stream().anyMatch(x -> x.name().equals("Restart check") && !x.passed())); again.lab.ready(true); play(again, bars, at, 1000); var now = again.lab.trades().stream().map(t -> t.signalKey).toList(); assertEquals(now.size(), (int) now.stream().distinct().count()); assertTrue(now.containsAll(keys));
    }
    @Test void exitsSayHowSureTheyAre() {
        var bars = days(5, 16, 5000, 1); var b = bench(new Memory(), lab()); play(b, bars, 400, 3); var l = b.lab.trades().stream().filter(PaperTrade::open).toList(); var now = b.clock.now.plusSeconds(5); var t = l.get(0); double p = t.target + t.side * 5;
        b.lab.onQuotes(Map.of("MCX_FO|1", new CommodityBroker.Quote(p, 0, 0, 1, 1, now, now)), now); assertTrue(t.open(), "no buyer or seller: nothing is claimed"); b.lab.onQuotes(Map.of("MCX_FO|1", new CommodityBroker.Quote(p, p - 40, p + 40, 1, 1, now, now)), now.plusSeconds(1)); assertFalse(t.open() && t.side > 0 && p - 40 >= t.target); // a wide gap never stops an exit
        b.lab.onQuotes(Map.of("MCX_FO|1", full(p, now.plusSeconds(2))), now.plusSeconds(2)); assertFalse(t.open()); assertEquals("VERIFIED", t.exitQuality); assertFalse(t.estimatedExit); assertTrue(CommodityMl.counts(t));
        var c = bench(new Memory(), lab()); play(c, bars, 400, 3); var u = c.lab.trades().stream().filter(PaperTrade::open).toList(); var end = u.get(0).openedAt.atZone(MarketHours.IST).toLocalDate().atTime(23, 50).atZone(MarketHours.IST).toInstant(); c.lab.onQuotes(Map.of(), end); for (var x : u) { assertFalse(x.open()); assertEquals("UNVERIFIED", x.exitQuality); assertTrue(x.estimatedExit); assertFalse(CommodityMl.counts(x), "never used for results or learning"); }
        var e = bench(new Memory(), lab()); int i = play(e, bars, 400, 1); var v = e.lab.trades().stream().filter(PaperTrade::open).findFirst().orElseThrow(); e.lab.replay(v, bars.subList(i + 1, Math.min(bars.size(), i + 170)), v.openedAt.plusSeconds(20 * 3600)); assertFalse(v.open()); assertEquals("ESTIMATED", v.exitQuality);
    }
    @Test void theEmergencyStopStopsEntriesNotExits() {
        var bars = days(5, 16, 5000, 1); var b = bench(new Memory(), lab()); int i = play(b, bars, 400, 3); var open = b.lab.trades().stream().filter(PaperTrade::open).toList(); int had = b.lab.trades().size(); b.lab.kill(false); assertFalse(b.main.state().on, "the main commodity strategy stops too"); play(b, bars, i + 1, 1000); assertEquals(had, b.lab.trades().size()); assertTrue(open.stream().noneMatch(PaperTrade::open), "stops, targets and time limits went on");
        b.lab.resume(); assertTrue(b.main.state().on); var c = bench(new Memory(), lab()); play(c, bars, 400, 3); var l = c.lab.trades().stream().filter(PaperTrade::open).toList(); c.lab.kill(true); var now = c.clock.now.plusSeconds(3); c.lab.onQuotes(Map.of("MCX_FO|1", full(l.get(0).last, now)), now); for (var t : l) assertFalse(t.open()); assertThrows(IllegalArgumentException.class, () -> c.lab.set("no-such-one", true)); c.lab.set("vwap", false); assertEquals(12, c.lab.off().size());
    }
    @Test void badPricesOpenNothing() {
        var bars = days(5, 16, 5000, 1); var c = lab(); var b = bench(new Memory(), c); var l = b.lab.side("CRUDE"); l.contract = FUT; l.unit = new Depth.Unit(100); int tried = 0;
        for (int i = 400; i < bars.size() && tried < 12; i++) { var end = bars.get(i).time().plusSeconds(300); b.clock.now = end.plusSeconds(14); day(b, end); if (i % 100 == 0) for (var t : List.of("gas", "oil")) b.main.confirmReport(t); var now = b.clock.now; double p = bars.get(i).close();
            for (var o : b.lab.take(CRUDE, l, bars.subList(Math.max(0, i - 900), i + 1), now)) { tried++; var good = full(p, now); b.lab.fill(CRUDE, l, o, null, now); b.lab.fill(CRUDE, l, o, good, now); /* unit not known yet */ l.unit.see(depth(1, 2, 3)); b.lab.fill(CRUDE, l, o, full(p, now.minusSeconds(8)), now); b.lab.fill(CRUDE, l, o, new CommodityBroker.Quote(p, p - 1, p + 1, 1, 1, now.minusSeconds(90), now, 5, 5, good.depth()), now); b.lab.fill(CRUDE, l, o, new CommodityBroker.Quote(p, p - 1, p + 1, 1, 1, now, now, 5, 5, null), now); b.lab.fill(CRUDE, l, o, new CommodityBroker.Quote(p, p - 1, p + 1, 1, 1, now, now, 1, 1, depth(p - 1, p + 1, 1)), now); b.lab.fill(CRUDE, l, o, new CommodityBroker.Quote(p, p - 9, p + 9, 1, 1, now, now, 5, 5, depth(p - 9, p + 9, 9, 9)), now); l.unit = new Depth.Unit(100); } }
        assertTrue(tried > 0); assertEquals(0, b.lab.trades().size());
    }

    /* ---------- past prices ---------- */

    static Stitch.Part part(String key, LocalDate e, List<Ohlcv> l) { return new Stitch.Part(key, e, l); }
    @Test void contractsAreJoinedInTime() {
        var a = days(1, 20, 5000, 1); var days = a.stream().map(b -> b.time().atZone(MarketHours.IST).toLocalDate()).distinct().toList(); var exp = days.get(14); var later = a.stream().map(b -> new Ohlcv(b.time(), b.open() + 70, b.high() + 70, b.low() + 70, b.close() + 70, b.volume(), b.oi())).toList(); var near = a.stream().filter(b -> !b.time().atZone(MarketHours.IST).toLocalDate().isAfter(exp)).toList();
        var r = Stitch.join(List.of(part("B", exp.plusDays(30), later), part("A", exp, near)), 5); assertEquals(1, r.rolls()); assertEquals(0, r.gaps()); assertEquals(20, r.days()); var last = r.expiry().entrySet().stream().filter(e -> e.getValue().equals(exp)).map(Map.Entry::getKey).max(Comparator.naturalOrder()).orElseThrow(); assertFalse(exp.isBefore(last.plusDays(5)), "changed five days before the end");
        for (int i = 0; i < a.size(); i++) assertEquals(a.get(i).close() + 70, r.bars().get(i).close(), 1e-9, "no jump where the contract changes"); var only = Stitch.join(List.of(part("B", days.get(0).plusDays(50), later)), 5); assertTrue(only.proxyDays() > 0 && only.proxyDays() < 20);
        var gap = Stitch.join(List.of(part("A", exp, near.stream().filter(b -> b.time().atZone(MarketHours.IST).toLocalDate().isBefore(days.get(5))).toList()), part("B", exp.plusDays(30), later.stream().filter(b -> !b.time().atZone(MarketHours.IST).toLocalDate().isBefore(days.get(5))).toList())), 5); assertEquals(1, gap.gaps(), "contracts that never overlap are counted");
    }
    @Test void candlesAreKeptForLater() throws Exception {
        var dir = Files.createTempDirectory("candles"); var x = new CandleArchive(dir); var a = days(1, 3, 5000, 1); var e = LocalDate.of(2027, 1, 19); x.add("CRUDE", "MCX_FO|1", e, a.subList(0, 200)); x.add("CRUDE", "MCX_FO|1", e, a.subList(150, a.size())); x.add("CRUDE", "MCX_FO|2", e.plusDays(30), a); var p = new CandleArchive(dir).parts("CRUDE"); assertEquals(2, p.size()); assertEquals(e, p.get(0).expiry()); assertEquals(a, p.get(0).bars()); assertNull(x.problem());
    }
    static List<PastTest.Market> markets(int n) { var l = new ArrayList<PastTest.Market>(); for (int i = 0; i < 2; i++) l.add(new PastTest.Market(i == 0 ? CRUDE : GOLD, Stitch.join(List.of(part("K" + i, LocalDate.of(2027, 2, 26), days(20 + i, n, i == 0 ? 5000 : 12_000, 1))), 5), 30)); return l; }
    @Test void thePastTestPlaysTheSameRules() {
        var k = config(); var c = lab(); var ms = markets(24); var test = new PastTest(ms, k, c, reports(k)); int n = 0, left = 0;
        for (var id : List.of("ema50-cross.BUY.5m.2R", "ema50-cross.SELL.15m.3R", "ema20-pullback.BUY.5m.2R", "range.SELL.5m.1.5R", "ema50-cross.SELL.5m.2R+trail=atr+exit=ema+hold=30")) {
            var p = Plan.parse(id); var r = test.run(p); n += r.trades().size(); left += r.left().size();
            for (var t : r.trades()) { var m = ms.stream().filter(x -> x.spec.id().equals(t.commodity)).findFirst().orElseThrow(); var tech = m.tech(p.frame(), 50); int i = tech.at(t.openedAt); assertEquals(tech.end(i), t.signalAt, "a finished candle"); double open = tech.s.o[i + 1]; assertTrue(p.side() * (t.entry - open) > 0, "worse than the next opening price"); assertTrue(t.closedAt.isAfter(t.openedAt)); assertEquals(Tech.day(t.openedAt), Tech.day(t.closedAt.minusSeconds(1))); assertTrue(Duration.between(t.openedAt, t.closedAt).toMinutes() <= p.holdMinutes() + p.frame()); assertEquals("SIMULATED", t.exitQuality); assertFalse(CommodityMl.counts(t), "past prices never teach the model"); }
        } assertTrue(n > 30, n + " trades"); assertTrue(left > 0);
        var one = new PastTest(ms, k, c, reports(k)).run(Plan.parse("ema50-cross.BUY.5m.2R")).trades(); var half = markets(24); var shorter = new ArrayList<PastTest.Market>(); for (var m : half) shorter.add(new PastTest.Market(m.spec, Stitch.join(List.of(part("K", LocalDate.of(2027, 2, 26), m.row.bars().subList(0, 174 * 12))), 5), 30)); var first = new PastTest(shorter, k, c, reports(k)).run(Plan.parse("ema50-cross.BUY.5m.2R")).trades(); assertTrue(first.size() > 3); for (int i = 0; i < first.size(); i++) { assertEquals(one.get(i).openedAt, first.get(i).openedAt); assertEquals(one.get(i).netInr, first.get(i).netInr, 1e-6, "later days change nothing before them"); }
    }
    @Test void theLastDaysStayClosed() {
        var k = config(); var c = lab(); var mem = new Memory(); var r = new LabResearch(k, c, null, reports(k), null, mem); var seal = new LabResearch.Seal(); var out = r.report(markets(24), List.of(), k, c, reports(k), seal, x -> { }); @SuppressWarnings("unchecked") var lines = (List<LabResearch.Line>) out.get("lines"); assertEquals(188, lines.size(), "all but the ones that need order flow, with the 8 one-change exit variants and the 60 filter variants");
        for (var l : lines) { boolean ok = LabResearch.good(l.choose(), c) && LabResearch.good(l.check(), c) && l.choose().trades() + l.check().trades() >= LabResearch.FEW; assertEquals(ok, l.closed() != null, l.id()); assertFalse(l.verdict().isBlank()); } assertEquals((int) lines.stream().filter(l -> l.closed() != null).count(), (int) out.get("passed")); assertEquals((int) out.get("passed") > 0, !seal.opened.isEmpty());
        var a = (LocalDate) out.get("chooseFrom"); assertTrue(a.isBefore((LocalDate) out.get("checkFrom")) && ((LocalDate) out.get("checkFrom")).isBefore((LocalDate) out.get("closedFrom"))); @SuppressWarnings("unchecked") var folds = (List<LabResearch.Fold>) out.get("walkForward"); assertEquals(4, folds.size()); for (var f : folds) assertTrue(f.to().isBefore((LocalDate) out.get("closedFrom")), "choosing never sees the closed days"); assertFalse(((List<?>) out.get("pairs")).isEmpty()); assertFalse(((List<?>) out.get("reasons")).isEmpty()); assertEquals(8, ((Map<?, ?>) out.get("by")).size());
        assertEquals("Too few trades to say anything", LabResearch.verdict(Metrics.of(List.of()), Metrics.of(List.of()), null, c));
    }

    /* ---------- learning ---------- */

    static PaperTrade taught(int n, double net) { var t = held(1, 5000, 4990, 5020); t.id = "L" + n; t.configId = "vwap.BUY.5m.2R"; t.family = "vwap"; t.version = Plan.VERSION; t.regime = "TREND_UP"; t.openedAt = T.minusSeconds(86_400L * (n % 40) + 600); t.closedAt = t.openedAt.plusSeconds(300); t.status = "CLOSED"; t.exitQuality = "VERIFIED"; t.netInr = net; t.grossInr = net + 100; t.costsInr = 100.0; t.riskInr = 1000; t.facts = new LinkedHashMap<>(); for (var f : LabRules.FEATURES) t.facts.put(f, 1.0); t.facts.put("flow1m", null); return t; }
    static Map<String, Object> model(String version, boolean pass, List<String> features) { var leaf = Map.of("feature", 0, "threshold", 0.5, "yes", 1, "no", 2, "missing", 1, "leaf", 0); var a = Map.of("feature", -1, "threshold", 0, "yes", 0, "no", 0, "missing", 0, "leaf", -0.5); var b = Map.of("feature", -1, "threshold", 0, "yes", 0, "no", 0, "missing", 0, "leaf", 0.5); return new LinkedHashMap<>(Map.of("schema", LabRules.SCHEMA, "version", version, "intercept", 0, "trees", List.of(List.of(leaf, a, b)), "calibrationA", 1, "calibrationB", 0, "winR", 1.8, "lossR", 1.0, "samples", 600, "validation", Map.of("passesScreen", pass, "strategy", "vwap.5m.2R", "features", features))); }
    @Test void modelsNeedAPersonAndCanBeTakenBack() throws Exception {
        var c = new LabConfig(); var dir = Files.createTempDirectory("ml"); var ml = new CommodityMl(c, dir); var j = new ObjectMapper(); var l = new ArrayList<PaperTrade>(); for (int i = 0; i < 60; i++) l.add(taught(i, i % 3 == 0 ? 900 : -400)); var bad = taught(99, 5000); bad.exitQuality = "ESTIMATED"; l.add(bad); var old = taught(98, 5000); old.version = "lab-v0"; l.add(old); ml.source(() -> l); ml.tick();
        var f = dir.resolve("vwap.5m.2R"); var rows = j.readTree(f.resolve("trades.json").toFile()); assertEquals(60, rows.size(), "only checked trades of these rules"); assertEquals(LabRules.FEATURES.size(), rows.get(0).path("x").size()); assertTrue(rows.get(0).path("x").get(LabRules.FEATURES.indexOf("flow1m")).isNull()); assertTrue(j.readTree(dir.resolve("settings.json").toFile()).path("minTrades").asInt() == 500);
        var p = Plan.parse("vwap.BUY.5m.2R"); var t = taught(1, 0); assertThrows(IllegalArgumentException.class, () -> ml.approve("vwap.5m.2R")); j.writeValue(f.resolve("candidate.json").toFile(), model("m1", false, LabRules.FEATURES)); assertThrows(IllegalArgumentException.class, () -> ml.approve("vwap.5m.2R")); j.writeValue(f.resolve("candidate.json").toFile(), model("m1", true, List.of("other"))); assertThrows(IllegalArgumentException.class, () -> ml.approve("vwap.5m.2R")); assertThrows(IllegalArgumentException.class, () -> ml.approve("../x"));
        j.writeValue(f.resolve("candidate.json").toFile(), model("m1", true, LabRules.FEATURES)); ml.tick(); ml.opinion(p, t); assertNull(t.model, "a new model does nothing by itself"); ml.approve("vwap.5m.2R"); ml.opinion(p, t); assertEquals("m1", t.model); assertTrue(t.probability > 0.5 && t.expectedR > 0); double stop = t.stop, target = t.target; ml.opinion(p, t); assertEquals(stop, t.stop, 1e-9); assertEquals(target, t.target, 1e-9);
        j.writeValue(f.resolve("candidate.json").toFile(), model("m2", true, LabRules.FEATURES)); ml.approve("vwap.5m.2R"); ml.opinion(p, t); assertEquals("m2", t.model); ml.back("vwap.5m.2R"); ml.opinion(p, t); assertEquals("m1", t.model); assertThrows(IllegalArgumentException.class, () -> ml.back("vwap.5m.2R"));
        ml.approve("vwap.5m.2R"); for (int i = 0; i < 40; i++) { var x = taught(200 + i, -900); x.model = "m2"; x.probability = 0.9; l.add(x); } ml.load(l, Instant.now()); t.model = null; ml.opinion(p, t); assertEquals("m1", t.model, "m2 got worse, so the earlier one is back"); for (int i = 0; i < 40; i++) { var x = taught(300 + i, -900); x.model = "m1"; x.probability = 0.9; l.add(x); } ml.load(l, Instant.now()); t.model = null; ml.opinion(p, t); assertNull(t.model, "with none left the rules go on alone"); assertNotNull(ml.status(l).get("sets"));
    }
    @Test void factsAreKnownAtTheTimeOfTheTrade() {
        var k = config(); var c = lab(); var a = days(4, 14, 5000, 1); var t = new Tech(a, 5, 30); var p = Plan.parse("ema50-cross.BUY.5m.2R"); int n = 0;
        for (int i = 200; i < t.n - 50; i++) { var u = p.family().look(t, i, 1, k, CRUDE, null); if (u == null) continue; n++; var h = new Tech(a.subList(0, i + 1), 5, 30); double e = u.price() + 2, g = LabRules.target(p, e, u.stop(), CRUDE); if (!(e > u.stop())) continue; assertEquals(LabRules.facts(p, LabRules.scene(CRUDE, h, null, i, c, null, 9, "NONE"), e, u.stop(), g, k, null), LabRules.facts(p, LabRules.scene(CRUDE, t, null, i, c, null, 9, "NONE"), e, u.stop(), g, k, null)); if (n > 15) break; } assertTrue(n > 5); assertEquals(32, LabRules.FEATURES.size());
    }

    /* ---------- the live line, results, safety ---------- */

    static final class Fake implements CommodityFeed.Line { boolean up, broken; int opened; List<String> keys = List.of(); public void open(List<String> k) { opened++; if (broken) throw new IllegalStateException("no"); up = true; keys = k; } public boolean up() { return up; } public void close() { up = false; } public void change(List<String> a, List<String> r) { keys = a; } }
    static MarketTick tick(String key, double p, double bid, double ask, long vol, long oi, Instant t) { return new MarketTick(key, BigDecimal.valueOf(p), BigDecimal.valueOf(bid), BigDecimal.valueOf(ask), 1, 1, vol, oi, BigDecimal.ZERO, BigDecimal.ZERO, t, t); }
    @Test void theLineComesBackByItself() {
        var f = new Fake(); var clock = new Tick(T); var x = new CommodityFeed(f, clock); assertNull(x.keep(List.of("A"), false)); assertEquals(0, f.opened, "closed exchange: no line"); x.keep(List.of("A"), true); assertEquals(1, f.opened); assertNull(x.keep(List.of("A"), true)); x.keep(List.of("A", "B"), true); assertEquals(List.of("B"), f.keys, "only the new contract is added");
        f.up = false; f.broken = true; clock.now = T.plusSeconds(30); assertEquals("DOWN", x.keep(List.of("A", "B"), true)); int n = f.opened; clock.now = T.plusSeconds(32); x.keep(List.of("A", "B"), true); assertEquals(n, f.opened, "waits a little longer every time"); f.broken = false; clock.now = T.plusSeconds(200); assertNull(x.keep(List.of("A", "B"), true)); assertEquals("BACK", x.keep(List.of("A", "B"), true)); assertEquals(2, f.keys.size(), "everything is asked for again");
        x.onTick(tick("A", 100, 99, 100, 10, 500, clock.now)); clock.now = clock.now.plusSeconds(CommodityFeed.SILENT + 5); int m = f.opened; x.keep(List.of("A", "B"), true); clock.now = clock.now.plusSeconds(20); x.keep(List.of("A", "B"), true); assertTrue(f.opened > m, "connected but silent counts as broken");
    }
    @Test void orderFlowIsAnEstimateAndSaysWhenItDoesNotKnow() {
        var clock = new Tick(T); var x = new CommodityFeed(new Fake(), clock); assertNull(x.view("A", List.of(), 5, null)); long v = 1000; for (int s = 0; s <= 1000; s++) { clock.now = T.plusSeconds(s); v += s % 4 == 0 ? 1 : 5; x.onTick(tick("A", s % 4 == 0 ? 99 : 100, 99, 100, v, 5000 + s, clock.now)); } x.onBook("A", 100, 700, 300, 99);
        var f = x.view("A", days(1, 1, 5000, 1), 5, null); assertNotNull(f); for (int w : FlowView.WINDOWS) assertTrue(f.d(w) != null && f.d(w) > 0.5, FlowView.name(w) + " " + f.d(w)); assertEquals(0.4, f.book(), 1e-9); assertTrue(f.agree() > 0.5); assertEquals(-f.d(60), f.of(-1).d(60), 1e-9); assertTrue(x.oiChange("A", 15) > 0); clock.now = clock.now.plusSeconds(200); assertNull(x.view("A", List.of(), 5, null), "old numbers are not shown");
    }
    @Test void resultsAreAddedUpHonestly() {
        var l = new ArrayList<PaperTrade>(); double[] net = {900, -400, -400, -400, 1500, -100}; for (int i = 0; i < net.length; i++) { var t = taught(i, net[i]); t.openedAt = T.plusSeconds(600L * i); t.closedAt = t.openedAt.plusSeconds(300); t.mfeR = 1; t.maeR = 0.5; l.add(t); } var m = Metrics.of(l); assertEquals(6, m.trades()); assertEquals(1100, m.netInr(), 1e-6); assertEquals(1700, m.grossInr(), 1e-6); assertEquals(600, m.costsInr(), 1e-6); assertEquals(2400.0 / 1300, m.profitFactor(), 1e-9); assertEquals(1200, m.drawdownInr(), 1e-6); assertEquals(1.2, m.drawdownR(), 1e-9); assertEquals(3, m.losingRow()); assertEquals(1100 / 6.0 / 1000, m.avgNetR(), 1e-9); assertEquals(1, m.avgMfeR(), 1e-9); assertTrue(m.missing(new LabConfig()).contains("6 of 500 trades")); assertEquals(1, Metrics.by(l, t -> t.name).size());
        assertEquals("NONE", LabRules.event(GOLD, reports(config()).calendar(), T, config())); var cal = reports(config()).calendar(); var r = cal.next("gas", T); assertEquals("BEFORE", LabRules.event(GAS, cal, r.minusSeconds(5400), config())); assertEquals("DURING", LabRules.event(GAS, cal, r.minusSeconds(600), config())); assertEquals("AFTER", LabRules.event(GAS, cal, r.plusSeconds(5400), config())); assertEquals(r.minusSeconds(300), LabRules.reportExit(GAS, cal, r.minusSeconds(5400)));
    }
    @Test void nothingHereCanPlaceARealOrder() throws Exception {
        assertFalse(new PaperBroker(new CommodityConfig()).realMoney()); try (var s = Files.walk(Path.of("src/main/java/com/marketai/commodity"))) { for (var f : s.filter(p -> p.toString().endsWith(".java")).toList()) { var text = Files.readString(f); for (var bad : List.of("ExecutionLedger", "com.marketai.broker", "com.marketai.risk", "/order/", "/orders", "place-order", "gtt")) assertFalse(text.contains(bad), f.getFileName() + " mentions " + bad); } }
    }
    @Test void theScreenGetsEverything() {
        var k = config(); var c = lab(); var bars = days(5, 16, 5000, 1); var b = bench(new Memory(), c); play(b, bars, 400, 3); var data = new CommodityData(null, null, null); var ml = new CommodityMl(c, Path.of("target", "no-such-models")); var feed = new CommodityFeed(new Fake(), b.clock); var research = new LabResearch(k, c, data, b.reports, new CandleArchive(Path.of("target", "none")), new NoJournal()); var v = new LabView(b.lab, c, k, b.main, feed, ml, b.reports, research, new CandleArchive(Path.of("target", "none")));
        var api = new LabController(v, b.lab, research, ml); var m = api.view(); assertEquals(10, ((List<?>) m.get("agents")).size()); assertEquals(200, ((List<?>) m.get("plans")).size(), "132 standard, 8 exit variants, 60 filter variants"); assertEquals(11, ((List<?>) m.get("families")).size()); assertEquals(4, ((List<?>) m.get("markets")).size()); assertFalse(((List<?>) m.get("trades")).isEmpty()); var shown = (Map<?, ?>) ((List<?>) m.get("trades")).get(0); assertEquals("CRUDEOIL FUT", shown.get("contract")); assertEquals("1 lot (100 barrels)", shown.get("quantity")); assertTrue((double) shown.get("margin") > 0 && (double) shown.get("risk") > 0 && (double) shown.get("reward") > 0, "amounts for the entry, the stop and the target"); assertTrue((boolean) api.stop(false).get("killed")); assertFalse((boolean) api.resume().get("killed")); api.strategy("orb", false); assertNotNull(api.strategy("nothing", true).get("refused")); assertNotNull(api.approve("nothing").get("refused")); assertNull(api.strategy("orb", true).get("refused")); assertEquals("IDLE", api.research().get("state"));
    }
}
