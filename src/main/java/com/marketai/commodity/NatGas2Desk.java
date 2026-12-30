package com.marketai.commodity;

import com.marketai.audit.Ohlcv;
import com.marketai.notice.Notices;
import com.marketai.phase4.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.*;
import java.util.*;

/**
 * Natural Gas Mini-2: a paper trader of its own for NATURALGASMINI with the rules of BandTrend on 2-hour candles. It does not change the normal Natural Gas Mini of the commodity desk:
 * it only reads the same contract and prices, keeps its own trades and its own switch, and is never added to the desk's results, lab or learning. One position at a time, one lot, paper only.
 */
@Service
public class NatGas2Desk {
    /** Where candles and prices come from; a test puts its own in place. */
    interface Source {
        CommodityData.Contract contract(); List<Ohlcv> candles(String key, LocalDate from, LocalDate to) throws InterruptedException; List<Ohlcv> today(String key);
        CommodityBroker.Quote quote(String key, Instant now); MarketHours.Day hours(LocalDate d);
    }
    public static final class Trade {
        public String id, side, why, contract, contractKey, reason; public Instant signalAt, openedAt, closedAt, lastCandle; public double entry, floor, exit, last, grossInr, costsInr, netInr; public Double riskPts, netR; public boolean armed, atClose; public int lots = 1;
        public boolean open() { return closedAt == null; } int dir() { return "BUY".equals(side) ? 1 : -1; }
    }
    public static final class Missed { public Instant at; public String side, why, reason; }
    public static final class State { public List<Trade> trades = new ArrayList<>(); public List<Missed> missed = new ArrayList<>(); public boolean on = true; public Instant looked; public long next = 1; }

    static final String KEY = "natgas2-desk-v1", NAME = "Natural Gas Mini-2", SYMBOL = "NATURALGASMINI"; static final int DAYS = 90, LATE_MINUTES = 15, QUOTE_SECONDS = 120;
    private final Source source; private final CommodityConfig k; private final Notices notices; private final Telegram telegram; private final Journal journal; private final Clock clock; private final CommoditySpec spec = CommoditySpec.of("NATGAS");
    private final State state; private boolean loadFailed, dirty; private String key, note = "Starting", problem; private List<Ohlcv> bars = List.of(); private BandTrend.Lines lines; private Instant loadedAt = Instant.EPOCH, refreshedAt = Instant.EPOCH, hoursTried = Instant.EPOCH;
    private MarketHours.Day hours; private CommodityBroker.Quote quote; private BandTrend.Signal buy, sell; private List<Map<String, Object>> past = List.of(); private Map<String, Object> pastTotal = Map.of();

    @Autowired
    public NatGas2Desk(CommodityDesk desk, CommodityData data, CommodityConfig k, Notices notices, Telegram telegram, Journal journal) {
        this(new Source() {
            public CommodityData.Contract contract() { var l = desk.live("NATGAS"); return l == null ? null : l.contract; }
            public List<Ohlcv> candles(String key, LocalDate from, LocalDate to) throws InterruptedException { return data.candles(key, BandTrend.FRAME, from, to, true); }
            public List<Ohlcv> today(String key) { return data.today(key, BandTrend.FRAME); }
            public CommodityBroker.Quote quote(String key, Instant now) { return data.quotes(List.of(key), now).get(key); }
            public MarketHours.Day hours(LocalDate d) { return data.hours(d); }
        }, k, notices, telegram, journal, Clock.systemUTC());
    }
    NatGas2Desk(Source source, CommodityConfig k, Notices notices, Telegram telegram, Journal journal, Clock clock) {
        this.source = source; this.k = k; this.notices = notices; this.telegram = telegram; this.journal = journal; this.clock = clock; State s = null;
        try { s = journal == null ? null : journal.load(KEY, State.class).orElse(null); } catch (RuntimeException e) { loadFailed = true; problem = "Saved Natural Gas Mini-2 trades could not be read; new entries are blocked until a restart"; }
        state = s == null ? new State() : s;
    }

    @Scheduled(scheduler = "commodity", initialDelay = 70_000, fixedDelay = 5_000)
    public void run() { try { step(clock.instant()); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } catch (RuntimeException e) { synchronized (this) { note = "Something failed (" + e.getClass().getSimpleName() + "); trying again"; } } save(); }

    synchronized void step(Instant now) throws InterruptedException {
        var day = now.atZone(MarketHours.IST).toLocalDate();
        if ((hours == null || !hours.date().equals(day)) && Duration.between(hoursTried, now).getSeconds() >= 60) { hoursTried = now; try { hours = source.hours(day); } catch (RuntimeException e) { note = "The exchange hours could not be read; trying again"; } }
        var c = source.contract(); var open = openTrade();
        if (c == null && open == null) { note = "Waiting for the Natural Gas Mini contract"; return; }
        String want = c != null ? c.key() : open.contractKey; boolean trading = hours != null && hours.trading(now);
        if (!want.equals(key) || bars.isEmpty()) { if (Duration.between(loadedAt, now).getSeconds() < 60) return; loadedAt = now; take(source.candles(want, day.minusDays(DAYS), day.minusDays(1)), now, true); key = want; }
        else if (trading && Duration.between(refreshedAt, now).getSeconds() >= 30) { refreshedAt = now; try { take(source.today(want), now, false); } catch (RuntimeException e) { note = "Today's candles could not be read; trying again"; } }
        else take(List.of(), now, false);
        if (lines == null || lines.n == 0) { note = "No 2-hour candles yet"; return; }
        int last = lines.n - 1; buy = BandTrend.buy(lines, last); sell = BandTrend.sell(lines, last);
        if (trading && (open != null || buy.fired() || sell.fired())) { var tk = open != null ? open.contractKey : c != null ? c.key() : null; if (tk != null) try { quote = source.quote(tk, now); } catch (RuntimeException e) { quote = null; } }
        if (open != null) manage(open, last, now, trading);
        if (openTrade() == null && (state.looked == null || lines.at[last].isAfter(state.looked))) { enter(c, last, now, trading); state.looked = lines.at[last]; dirty = true; }
        note = !state.on ? "Switched off: no new paper trades" : !trading ? "The exchange is closed" : openTrade() != null ? "In a paper trade" : "Watching for the next finished 2-hour candle";
    }

    /** Keeps finished candles only; a candle still running is left out until it closes. */
    private void take(List<Ohlcv> fresh, Instant now, boolean all) {
        var m = new TreeMap<Instant, Ohlcv>(); if (!all) for (var b : bars) m.put(b.time(), b); for (var b : fresh) m.put(b.time(), b);
        var done = new ArrayList<Ohlcv>(); for (var b : m.values()) if (finished(b.time(), now)) done.add(b);
        if (done.size() != bars.size() || !done.isEmpty() && !done.get(done.size() - 1).equals(bars.isEmpty() ? null : bars.get(bars.size() - 1))) { bars = done; lines = new BandTrend.Lines(bars); history(); }
    }
    boolean finished(Instant at, Instant now) {
        if (!at.plusSeconds(60L * BandTrend.FRAME).isAfter(now)) return true; var h = hours;
        if (at.atZone(MarketHours.IST).toLocalDate().isBefore(now.atZone(MarketHours.IST).toLocalDate())) return true; // the last candle of an earlier day is short but done
        return h != null && h.close() != null && at.isBefore(h.close()) && !now.isBefore(h.close());
    }

    private void manage(Trade t, int last, Instant now, boolean trading) {
        var p = position(t); boolean fresh = quote != null && quote.fresh(now, QUOTE_SECONDS); double px = fresh ? (t.dir() > 0 ? (quote.bid() > 0 ? quote.bid() : quote.last()) : (quote.ask() > 0 ? quote.ask() : quote.last())) : 0;
        if (fresh) t.last = quote.last();
        for (int i = 0; i < lines.n; i++) {
            if (!lines.at[i].isAfter(t.lastCandle)) continue; String r = BandTrend.afterCandle(p, lines, i); t.armed = p.armed; t.lastCandle = lines.at[i]; dirty = true;
            if (r != null) { boolean touch = r.startsWith("Touched"); double x = touch ? BandTrend.touchPrice(p, lines, i) : fresh && i == last ? px : lines.c[i]; close(t, x, now, r, !fresh || touch || i != last); return; }
        }
        if (trading && fresh) { String r = BandTrend.live(p, lines, last, quote.last()); if (r != null) close(t, px, now, r, false); }
    }
    private void enter(CommodityData.Contract c, int last, Instant now, boolean trading) {
        var s = buy.fired() ? buy : sell.fired() ? sell : null; if (s == null || c == null) return; var end = lines.at[last].plusSeconds(60L * BandTrend.FRAME); var why = new StringBuilder();
        if (!state.on) why.append("Switched off"); else if (loadFailed) why.append("Saved trades could not be read"); else if (!trading) why.append("The exchange is closed");
        else if (Duration.between(end.isAfter(now) ? now : end, now).toMinutes() > LATE_MINUTES) why.append("The signal came more than " + LATE_MINUTES + " minutes ago (the app was not watching)");
        else if (quote == null || !quote.fresh(now, QUOTE_SECONDS)) why.append("No fresh price");
        if (why.length() > 0) { if (state.on) miss(lines.at[last], s, why.toString()); return; }
        double entry = s.side() > 0 ? (quote.ask() > 0 ? quote.ask() : quote.last()) : (quote.bid() > 0 ? quote.bid() : quote.last());
        var t = new Trade(); t.id = "NG2-" + state.next++; t.side = s.side() > 0 ? "BUY" : "SELL"; t.why = s.why(); t.contract = c.symbol(); t.contractKey = c.key(); t.signalAt = lines.at[last]; t.openedAt = now; t.lastCandle = lines.at[last]; t.entry = entry; t.last = quote.last();
        t.floor = s.stop(); t.armed = !BandTrend.BAND.equals(s.why()); double risk = s.side() * (entry - s.stop()); t.riskPts = risk > 0 ? risk : null; state.trades.add(t); dirty = true; save();
        tell(t.id + "-in", "INFO", NAME + ": paper " + (s.side() > 0 ? "buy" : "sell"), (s.side() > 0 ? "Bought" : "Sold") + " 1 lot of " + c.symbol() + " at " + entry + ". " + s.why() + ". It ends at the " + (s.side() > 0 ? "upper" : "lower") + " band or at a 2-hour close beyond the Supertrend.", now);
    }
    private void close(Trade t, double exit, Instant now, String reason, boolean atClose) {
        t.exit = exit; t.closedAt = now; t.reason = reason; t.atClose = atClose; t.last = exit; t.grossInr = t.dir() * (exit - t.entry) * spec.perPoint() * t.lots;
        t.costsInr = Risk.costs(spec, k, t.dir() > 0 ? t.entry : exit, t.dir() > 0 ? exit : t.entry) * t.lots; t.netInr = t.grossInr - t.costsInr; t.netR = t.riskPts != null ? t.netInr / (t.riskPts * spec.perPoint() * t.lots) : null; dirty = true; save();
        tell(t.id + "-out", t.netInr > 0 ? "GOOD" : "BAD", NAME + ": paper trade closed", reason + " at " + exit + ", " + (t.netInr < 0 ? "−" : "+") + Risk.inr(Math.abs(t.netInr)) + " after costs", now);
    }
    private void miss(Instant at, BandTrend.Signal s, String reason) { var m = new Missed(); m.at = at; m.side = s.side() > 0 ? "BUY" : "SELL"; m.why = s.why(); m.reason = reason; state.missed.add(m); while (state.missed.size() > 100) state.missed.remove(0); dirty = true; }
    private static BandTrend.Position position(Trade t) { var p = new BandTrend.Position(); p.side = t.dir(); p.why = t.why; p.entry = t.entry; p.floor = t.floor; p.armed = t.armed; p.openedAt = t.openedAt; return p; }
    Trade openTrade() { return state.trades.stream().filter(Trade::open).findFirst().orElse(null); }

    /** The rules over the candles that are loaded: a look back with prices only, after costs, not a promise. */
    private void history() {
        var l = new ArrayList<Map<String, Object>>(); int won = 0, n = 0; double net = 0;
        for (var p : BandTrend.history(lines)) {
            boolean done = p.out() != null; double gross = p.side() * (p.exit() - p.entry()) * spec.perPoint(), cost = Risk.costs(spec, k, p.side() > 0 ? p.entry() : p.exit(), p.side() > 0 ? p.exit() : p.entry()), x = gross - cost;
            if (done) { n++; net += x; if (x > 0) won++; } l.add(CommodityDesk.mapOf("side", p.side() > 0 ? "BUY" : "SELL", "why", p.why(), "in", p.in(), "entry", p.entry(), "out", p.out(), "exit", p.exit(), "reason", p.reason(), "netInr", x));
        }
        Collections.reverse(l); past = l.stream().limit(30).toList(); pastTotal = CommodityDesk.mapOf("trades", n, "won", won, "lost", n - won, "netInr", net, "from", lines.n > BandTrend.BB ? lines.at[BandTrend.BB] : null, "to", lines.n > 0 ? lines.at[lines.n - 1] : null, "candles", lines.n);
    }

    private void tell(String id, String tone, String title, String text, Instant now) {
        try { if (notices != null && notices.add("Commodity trade", tone, title, text, SYMBOL, "ng2-" + id, now) && k.telegram && telegram != null) telegram.send("Commodity (paper): " + title + ". " + text); } catch (RuntimeException e) { /* an alert that fails must not hold up a trade */ }
    }
    private void save() { if (!dirty || loadFailed || journal == null) return; synchronized (this) { try { journal.save(KEY, state); dirty = false; } catch (RuntimeException e) { problem = "Natural Gas Mini-2 trades could not be saved; trying again"; } } }

    public synchronized void on(boolean on) { state.on = on; dirty = true; save(); }

    public synchronized Map<String, Object> view() {
        var now = clock.instant(); var m = new LinkedHashMap<String, Object>(); m.put("name", NAME); m.put("symbol", SYMBOL); m.put("version", BandTrend.VERSION); m.put("paper", true); m.put("on", state.on); m.put("note", note); m.put("problem", problem);
        m.put("rules", CommodityDesk.mapOf("frame", BandTrend.FRAME, "bb", BandTrend.BB, "mult", BandTrend.MULT, "factor", BandTrend.FACTOR, "atr", BandTrend.ATR, "late", LATE_MINUTES));
        m.put("price", quote == null ? null : quote.last()); m.put("trading", hours != null && hours.trading(now));
        if (lines != null && lines.n > 0) { int i = lines.n - 1; m.put("candle", CommodityDesk.mapOf("at", lines.at[i], "end", lines.at[i].plusSeconds(60L * BandTrend.FRAME), "close", lines.c[i], "upper", num(lines.upper[i]), "middle", num(lines.mid[i]), "lower", num(lines.lower[i]), "supertrend", num(lines.st[i]), "green", lines.dir[i] > 0, "count", lines.n)); }
        m.put("buy", sig(buy)); m.put("sell", sig(sell)); var t = openTrade(); m.put("open", t);
        var closed = state.trades.stream().filter(x -> !x.open()).toList(); var list = new ArrayList<>(closed); Collections.reverse(list); m.put("trades", list.stream().limit(100).toList());
        double net = closed.stream().mapToDouble(x -> x.netInr).sum(); long won = closed.stream().filter(x -> x.netInr > 0).count(); m.put("total", CommodityDesk.mapOf("trades", closed.size(), "won", won, "lost", closed.size() - won, "netInr", net));
        var miss = new ArrayList<>(state.missed); Collections.reverse(miss); m.put("missed", miss.stream().limit(20).toList()); m.put("past", past); m.put("pastTotal", pastTotal); return m;
    }
    private static Map<String, Object> sig(BandTrend.Signal s) { return s == null ? null : CommodityDesk.mapOf("fired", s.fired(), "why", s.why(), "text", s.text(), "checks", s.checks()); }
    private static Double num(double v) { return Double.isFinite(v) ? Math.round(v * 100) / 100.0 : null; }
    State state() { return state; } BandTrend.Lines lines() { return lines; }
}
