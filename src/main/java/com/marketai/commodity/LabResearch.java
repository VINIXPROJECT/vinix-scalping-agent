package com.marketai.commodity;

import com.marketai.phase4.Journal;
import org.springframework.stereotype.Service;

import java.time.*;
import java.util.*;

/**
 * The big test on past prices: every strategy, then one change at a time. The days are divided in order: the first part to choose, the next to check the choice, and a last part that stays closed. A
 * strategy's result on the closed days is worked out only after it passed both earlier parts, and the app counts how often that happened. Nothing is ever switched on because of a result here.
 */
@Service
public class LabResearch {
    public record Line(String id, String strategy, String side, int frame, double target, boolean baseline, Metrics choose, Metrics check, Metrics closed, String verdict) { }
    public record Pair(String change, String without, String with, int pairs, double withoutInr, double withInr, Double perTradeDifferenceR) { }
    public record Reason(String check, int left, int wouldHaveWon, int wouldHaveLost, double missedInr, double savedInr) { }
    public record Fold(LocalDate from, LocalDate to, String chosen, Metrics then) { }
    public record Quality(String commodity, int days, int candles, int proxyDays, int rolls, int rollsWithoutOverlap, double emptyPct, LocalDate from, LocalDate to, List<String> contracts, String note) { }
    public static final class Seal { public Map<String, Integer> opened = new TreeMap<>(); }
    static final String KEY = "commodity-lab-seal-v1"; static final int FEW = 30;

    private final CommodityConfig k; private final LabConfig c; private final CommodityData data; private final InventoryWatch inventory; private final CandleArchive archive; private final Journal journal; private volatile Map<String, Object> last = Map.of("state", "IDLE"); private volatile boolean running;
    public LabResearch(CommodityConfig k, LabConfig c, CommodityData data, InventoryWatch inventory, CandleArchive archive, Journal journal) { this.k = k; this.c = c; this.data = data; this.inventory = inventory; this.archive = archive; this.journal = journal; }
    public Map<String, Object> status() { return last; }
    public synchronized Map<String, Object> start() { if (running) return last; running = true; say("Loading contracts"); var t = new Thread(this::all, "commodity-lab-research"); t.setDaemon(true); t.setPriority(Thread.MIN_PRIORITY); t.start(); return last; }
    private void say(String note) { last = Map.of("state", "RUNNING", "note", note); }

    private void all() {
        try {
            if (!data.loggedIn()) throw new IllegalStateException("Log in to Upstox first"); var today = LocalDate.now(MarketHours.IST); var listed = data.listed(today); var markets = new ArrayList<PastTest.Market>(); var quality = new ArrayList<Quality>();
            for (var s : CommoditySpec.ALL) {
                say("Loading candles of " + s.name()); String note = ""; for (var x : listed.getOrDefault(s.id(), List.of()).stream().limit(3).toList()) try { archive.add(s.id(), x.key(), x.expiry(), data.candles(x.key(), 5, today.minusDays(k.historyDays), today.minusDays(1), false)); } catch (RuntimeException e) { note = "Upstox did not give the candles of " + x.symbol(); }
                var from = today.minusDays(k.historyDays); var parts = archive.parts(s.id()).stream().map(p -> new Stitch.Part(p.key(), p.expiry(), p.bars().stream().filter(b -> !b.time().atZone(MarketHours.IST).toLocalDate().isBefore(from) && b.time().atZone(MarketHours.IST).toLocalDate().isBefore(today)).toList())).filter(p -> !p.bars().isEmpty()).toList();
                var row = Stitch.join(parts, k.rollDays); quality.add(quality(s, row, note)); if (row.bars().size() > 400) markets.add(new PastTest.Market(s, row, c.openingMinutes));
            }
            if (markets.isEmpty()) throw new IllegalStateException("No usable candles"); last = report(markets, quality, k, c, inventory, seal(), this::say);
        } catch (Exception e) { if (e instanceof InterruptedException) Thread.currentThread().interrupt(); last = Map.of("state", "FAILED", "note", String.valueOf(e.getMessage())); } finally { running = false; }
    }
    private Seal seal() { try { return journal.load(KEY, Seal.class).orElseGet(Seal::new); } catch (RuntimeException e) { return new Seal(); } }
    private void keep(Seal s) { try { journal.save(KEY, s); } catch (RuntimeException ignored) { } }

    static Quality quality(CommoditySpec s, Stitch.Row r, String note) {
        int empty = 0, all = 0; var b = r.bars(); for (int i = 1; i < b.size(); i++) { long d = Duration.between(b.get(i - 1).time(), b.get(i).time()).toMinutes(); if (d > 0 && d < 300) { all += d / 5; empty += d / 5 - 1; } }
        var days = new ArrayList<>(r.expiry().keySet()); var text = note + (r.proxyDays() > 0 ? (note.isEmpty() ? "" : ". ") + r.proxyDays() + " early days use a later contract, because Upstox gives no candles of expired MCX contracts" : ""); return new Quality(s.name(), r.days(), b.size(), r.proxyDays(), r.rolls(), r.gaps(), all == 0 ? 0 : 100.0 * empty / all, days.isEmpty() ? null : days.get(0), days.isEmpty() ? null : days.get(days.size() - 1), r.keys(), text);
    }

    /** One change against the normal settings of the same strategy, on 1 to 2. */
    static List<String> changes(Plan p) {
        var l = new ArrayList<>(List.of("stop=swing", "stop=atr", "be=1", "be=2", "be=off", "hold=30", "hold=60", "trail=atr", "trail=swing", "exit=ema", "exit=vwap", "exit=momentum", "net=1", "net=1.2")); l.add(p.family().baseline ? "regime=on" : "regime=off"); if (p.family() == Family.EMA50_CROSS) { l.add("ema=20"); l.add("ema=34"); } return l;
    }

    Map<String, Object> report(List<PastTest.Market> markets, List<Quality> quality, CommodityConfig k, LabConfig c, InventoryWatch inventory, Seal seal, java.util.function.Consumer<String> say) {
        var days = new TreeSet<Long>(); for (var m : markets) for (var d : m.row.expiry().keySet()) days.add(d.toEpochDay()); var dl = new ArrayList<>(days); int n = dl.size(); if (n < 12) throw new IllegalStateException("Only " + n + " days of candles; at least 12 are needed");
        long a = dl.get(0), b = dl.get((int) (n * c.trainPart)), z = dl.get((int) (n * (c.trainPart + c.checkPart))), end = dl.get(n - 1) + 1; var test = new PastTest(markets, k, c, inventory); var plans = c.plans.stream().filter(p -> !p.family().live()).toList(); var results = new LinkedHashMap<String, PastTest.Result>(); var lines = new ArrayList<Line>(); var open = new ArrayList<PaperTrade>(); var left = new ArrayList<PastTest.Left>(); int at = 0, passed = 0;
        for (var p : plans) {
            if (at++ % 20 == 0) say.accept("Testing strategies: " + at + " of " + plans.size()); var r = test.run(p); results.put(p.id(), r); var x = Metrics.of(PastTest.between(r.trades(), a, b)); var y = Metrics.of(PastTest.between(r.trades(), b, z)); boolean ok = good(x, c) && good(y, c) && x.trades() + y.trades() >= FEW; Metrics w = null; if (ok) { passed++; w = Metrics.of(PastTest.between(r.trades(), z, end)); }
            lines.add(new Line(p.id(), p.family().label, p.sideWord(), p.frame(), p.targetR(), p.family().baseline, x, y, w, verdict(x, y, w, c))); open.addAll(PastTest.between(r.trades(), a, z)); for (var q : r.left()) { long d = Tech.day(q.at()); if (d < z) left.add(q); }
        }
        if (passed > 0) { seal.opened.merge(LocalDate.ofEpochDay(z) + " to " + LocalDate.ofEpochDay(end - 1), passed, Integer::sum); keep(seal); }
        lines.sort(Comparator.comparingDouble((Line l) -> l.check.trades() + l.choose.trades() < 10 ? -1e12 : l.check.netInr() + l.choose.netInr()).reversed());
        say.accept("Comparing one change at a time"); var pairs = pairs(test, a, z); var out = new LinkedHashMap<String, Object>(); out.put("state", "DONE"); out.put("at", Instant.now()); out.put("strategies", plans.size()); out.put("tested", plans.size() + (int) pairs.stream().map(Pair::with).distinct().count()); out.put("passed", passed);
        out.put("chooseFrom", LocalDate.ofEpochDay(a)); out.put("checkFrom", LocalDate.ofEpochDay(b)); out.put("closedFrom", LocalDate.ofEpochDay(z)); out.put("closedTo", LocalDate.ofEpochDay(end - 1)); out.put("closedOpened", seal.opened); out.put("lines", lines);
        out.put("by", groups(open)); out.put("walkForward", folds(plans, results, dl.stream().filter(d -> d < z).toList())); out.put("pairs", summary(pairs)); out.put("reasons", reasons(left)); out.put("quality", quality);
        out.put("assumed", List.of("No past buyer and seller prices exist, so half the usual gap and one tick are added to every fill", "Past waiting orders are not known, so an order is taken as filled only at the next candle's opening price", "Order flow does not exist for past days: \"" + Family.FLOW_MOMENTUM.label + "\" and all order-flow comparisons can only be judged on live paper trades", "Reports are taken as being on time", "Margin is estimated from the contract value")); return out;
    }
    static boolean good(Metrics m, LabConfig c) { return m.trades() >= 5 && m.netInr() > 0 && (m.profitFactor() == null || m.profitFactor() > c.minProfitFactor); }
    static String verdict(Metrics x, Metrics y, Metrics w, LabConfig c) {
        int n = x.trades() + y.trades(); if (n < FEW) return "Too few trades to say anything"; if (!(x.netInr() > 0)) return "Lost money"; if (!good(x, c)) return "Too weak in the first part"; if (!good(y, c)) return "Good at first, then not"; if (w == null || w.trades() < 5) return "Passed two parts; too few trades on the closed days"; return good(w, c) ? "Passed all three parts; now it must prove itself live on paper" : "Failed on the closed days";
    }
    static Map<String, Object> groups(List<PaperTrade> l) {
        var m = new LinkedHashMap<String, Object>(); m.put("Commodity", Metrics.by(l, t -> t.name)); m.put("Strategy", Metrics.by(l, t -> t.strategy)); m.put("Side", Metrics.by(l, t -> t.side > 0 ? "Buy" : "Sell")); m.put("Candle", Metrics.by(l, t -> t.frame + " min")); m.put("Target", Metrics.by(l, t -> "1 to " + Metrics.target(t)));
        m.put("Market type", Metrics.by(l, t -> Regime.valueOf(t.regime).label)); m.put("Weekly report", Metrics.by(l, t -> switch (String.valueOf(t.event)) { case "BEFORE" -> "In the 2 hours before"; case "DURING" -> "Around it"; case "AFTER" -> "In the 3 hours after"; default -> "Not near one"; })); m.put("Days to expiry", Metrics.by(l, Metrics::expiryBand)); return m;
    }
    /** The same ideas played twice, with and without one change. Only ideas that both versions traded are compared, so the difference is the change and nothing else. */
    private List<Pair> pairs(PastTest test, long a, long z) {
        var l = new ArrayList<Pair>();
        for (var p : c.plans) {
            boolean far = p.targetR() == 3; if (p.family().live() || p.targetR() == 1.5 || p.id().contains("+")) continue; var base = map(PastTest.between(test.run(p).trades(), a, z));
            for (var x : far ? List.of("be=1", "be=1.5") : changes(p)) { var q = Plan.parse(p.id() + "+" + x); var other = map(PastTest.between(test.run(q).trades(), a, z)); int n = 0; double u = 0, v = 0, r = 0; for (var e : base.entrySet()) { var o = other.get(e.getKey()); if (o == null) continue; n++; u += e.getValue().netInr; v += o.netInr; r += o.netInr / o.riskInr - e.getValue().netInr / e.getValue().riskInr; } boolean filter = x.startsWith("regime") || x.startsWith("ema") || x.startsWith("net"); if (filter) { u = base.values().stream().mapToDouble(t -> t.netInr).sum(); v = other.values().stream().mapToDouble(t -> t.netInr).sum(); } l.add(new Pair(far ? "3R " + x : x, p.id(), q.id(), n, u, v, filter || n == 0 ? null : r / n)); }
        }
        return l;
    }
    private static Map<String, PaperTrade> map(List<PaperTrade> l) { var m = new HashMap<String, PaperTrade>(); for (var t : l) m.put(t.commodity + "|" + t.signalAt, t); return m; }
    /** One line per kind of change, over all strategies. */
    static List<Map<String, Object>> summary(List<Pair> l) {
        var m = new LinkedHashMap<String, List<Pair>>(); for (var p : l) m.computeIfAbsent(p.change, x -> new ArrayList<>()).add(p); var out = new ArrayList<Map<String, Object>>();
        m.forEach((x, q) -> { int n = q.stream().mapToInt(Pair::pairs).sum(); double r = q.stream().filter(p -> p.perTradeDifferenceR != null).mapToDouble(p -> p.perTradeDifferenceR * p.pairs).sum(); boolean filter = q.stream().allMatch(p -> p.perTradeDifferenceR == null); out.add(CommodityDesk.mapOf("change", x, "strategies", q.size(), "better", q.stream().filter(p -> p.withInr > p.withoutInr + 1).count(), "worse", q.stream().filter(p -> p.withInr < p.withoutInr - 1).count(), "pairs", n, "withoutInr", q.stream().mapToDouble(Pair::withoutInr).sum(), "withInr", q.stream().mapToDouble(Pair::withInr).sum(), "perTradeR", filter || n == 0 ? null : r / n, "wholeResult", filter)); }); return out;
    }
    /** Choose the best on the past only, then see what it did in the days after. That is what choosing a strategy by its past result would really have brought. */
    static List<Fold> folds(List<Plan> plans, Map<String, PastTest.Result> results, List<Long> days) {
        var l = new ArrayList<Fold>(); int n = days.size(), start = n / 2, step = Math.max(1, (n - start) / 4); for (int q = 0; q < 4; q++) { int a = start + q * step, b = q == 3 ? n : a + step; if (a >= n) break; long from = days.get(a), to = b >= n ? days.get(n - 1) + 1 : days.get(b); String best = null; double top = 0; for (var p : plans) { var m = Metrics.of(results.get(p.id()).trades().stream().filter(t -> Tech.day(t.closedAt) < from).toList()); if (m.trades() >= 8 && m.netInr() > top) { top = m.netInr(); best = p.id(); } } l.add(new Fold(LocalDate.ofEpochDay(from), LocalDate.ofEpochDay(to - 1), best, best == null ? null : Metrics.of(PastTest.between(results.get(best).trades(), from, to)))); } return l;
    }
    /** What each check cost and saved, counted only where it was the only one that said no. */
    static List<Reason> reasons(List<PastTest.Left> l) {
        var m = new TreeMap<String, List<PastTest.Left>>(); for (var x : l) if (x.checks().size() == 1 && x.wouldInr() != null) m.computeIfAbsent(x.checks().get(0), y -> new ArrayList<>()).add(x); var out = new ArrayList<Reason>();
        m.forEach((n, q) -> out.add(new Reason(n, q.size(), (int) q.stream().filter(x -> x.wouldInr() > 0).count(), (int) q.stream().filter(x -> x.wouldInr() <= 0).count(), q.stream().mapToDouble(x -> Math.max(0, x.wouldInr())).sum(), q.stream().mapToDouble(x -> Math.max(0, -x.wouldInr())).sum()))); out.sort(Comparator.comparingInt(Reason::left).reversed()); return out;
    }
}
