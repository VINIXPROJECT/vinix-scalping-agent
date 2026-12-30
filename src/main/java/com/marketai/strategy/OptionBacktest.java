package com.marketai.strategy;

import com.fasterxml.jackson.databind.JsonNode;
import com.marketai.audit.AuditData;
import com.marketai.audit.Candles;
import com.marketai.audit.CostModel;
import com.marketai.audit.Ohlcv;
import com.marketai.upstox.UpstoxTokenService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Tests a rule on the REAL past prices of the options it would have bought (Upstox expired contracts, 1-minute candles, about the last six months).
 * The rule's signals come from the index candles, exactly as in SetupBacktester. Each signal then buys one lot of the option nearest the money, in the expiry
 * live trading would use, and is closed by the option's own stop or target or when the index trade ends, whichever comes first. Time decay, volatility and
 * expiry-day behaviour are therefore in the prices themselves. Not in the data: the bid and ask of the time (a fixed half spread is charged on both sides instead),
 * and the option's delta (0.5 is assumed, as for an option at the money).
 * It can only stop a rule from ordering by itself (see StrategyApproval); it never lets one through.
 */
@Service
public class OptionBacktest {
    public record Contract(String key, String type, double strike, int lot) {}
    public record Priced(Instant at, String contract, double entry, double exit, String why, double netInr) {}
    public record Result(String key, String symbol, String ruleId, String rule, String state, String note, int signals, int priced, int wins, double netInr,
                         Double profitFactor, double drawdownInr, double indexR, String from, String to, Instant at) {}
    public record Settings(double halfSpreadPct, double stopBuffer, boolean avoidExpiryDay, int minDaysToExpiry) {}
    record Saved(List<Result> results) {}

    /** Where past option prices come from; tests feed it directly. */
    public interface Source {
        List<LocalDate> expiries(String underlying) throws Exception;
        List<Contract> contracts(String underlying, LocalDate expiry) throws Exception;
        List<Ohlcv> minutes(String contract, LocalDate day) throws Exception;
    }

    public static final int MIN_TRADES = 20;
    static final double DELTA = 0.5;
    private static final String KEY = "option-backtest-v1";
    private final StrategyFinder finder;
    private final StrategyService strategy;
    private final HistoryLoader loader;
    private final UpstoxTokenService tokens;
    private final com.marketai.phase4.Journal journal;
    private final Source source;
    private final Settings settings;
    private final Map<String, Result> results = new LinkedHashMap<>();
    private volatile String progress = "";
    private volatile boolean running;
    private final ExecutorService exec = Executors.newSingleThreadExecutor(r -> { var t = new Thread(r, "option-backtest"); t.setDaemon(true); return t; });

    @Autowired
    public OptionBacktest(StrategyFinder finder, StrategyService strategy, HistoryLoader loader, UpstoxTokenService tokens, com.marketai.phase4.Journal journal, WebClient upstoxWebClient,
                          @Value("${strategy.option-test.half-spread-pct:0.5}") double halfSpreadPct, @Value("${strategy.scalp.min-days-to-expiry:1}") int minDays) {
        this(finder, strategy, loader, tokens, journal, new Upstox(upstoxWebClient, tokens),
                new Settings(Math.max(0, halfSpreadPct), strategy == null ? 1.25 : strategy.config().stopBuffer, strategy == null || strategy.config().avoidExpiryDay, minDays));
    }

    OptionBacktest(StrategyFinder finder, StrategyService strategy, HistoryLoader loader, UpstoxTokenService tokens, com.marketai.phase4.Journal journal, Source source, Settings settings) {
        this.finder = finder; this.strategy = strategy; this.loader = loader; this.tokens = tokens; this.journal = journal; this.source = source; this.settings = settings;
        try { if (journal != null) journal.load(KEY, Saved.class).ifPresent(s -> s.results().forEach(r -> results.put(r.key(), r))); } catch (RuntimeException ignored) { }
    }

    /** One index trade on real option prices, or null when the option cannot be priced. Pure. bars = that option's 1-minute candles of the day, oldest first. */
    static Priced price(SetupBacktester.Trade t, Contract c, List<Ohlcv> bars, Settings s, CostModel cost) {
        int i = 0;
        while (i < bars.size() && bars.get(i).time().isBefore(t.entryTime())) i++;
        if (i == bars.size() || bars.get(i).time().isAfter(t.entryTime().plusSeconds(180))) return null; // did not trade around the entry
        double open = bars.get(i).open(), half = Math.max(0.05, open * s.halfSpreadPct() / 100), entry = open + half;
        double stop = entry - DELTA * Math.abs(t.entry() - t.stop()) * s.stopBuffer(), target = entry + DELTA * Math.abs(t.target() - t.entry());
        if (!(stop > 0)) return null; // live refuses it too: the premium is too low for this stop
        double exit = Double.NaN; String why = "";
        for (; i < bars.size(); i++) {
            var b = bars.get(i);
            if (b.time().isAfter(t.exitTime().plusSeconds(300))) break; // no price near the exit
            if (b.low() <= stop) { exit = Math.min(stop, b.open()) - half; why = "Option stop"; break; } // both touched in one candle: the stop counts
            if (b.high() >= target) { exit = Math.max(target, b.open()) - half; why = "Option target"; break; }
            if (!b.time().isBefore(t.exitTime())) { exit = b.close() - half; why = "Index: " + t.exitReason(); break; }
        }
        if (Double.isNaN(exit)) return null;
        exit = Math.max(0.05, exit);
        return new Priced(t.entryTime(), c.key(), entry, exit, why, (exit - entry) * c.lot() - cost.roundTrip(entry, exit, c.lot()));
    }

    /** The expiry live trading would have used on that day, or null when it has not expired yet (no past prices for it). Pure. */
    static LocalDate expiryFor(List<LocalDate> past, LocalDate day, Settings s) {
        var later = past.stream().filter(e -> !e.isBefore(day)).map(LocalDate::toString).toList();
        String e = ExpiryChoice.choose(later, day, s.avoidExpiryDay(), s.minDaysToExpiry());
        if (e == null) return null;
        var d = LocalDate.parse(e);
        return s.avoidExpiryDay() && ChronoUnit.DAYS.between(day, d) < Math.max(1, s.minDaysToExpiry()) ? null : d;
    }

    /** All trades of one rule on one index. */
    static List<Priced> run(String underlying, List<SetupBacktester.Trade> trades, Source src, Settings s, CostModel cost, java.util.function.Consumer<String> say) throws Exception {
        var out = new ArrayList<Priced>();
        var past = src.expiries(underlying);
        var contracts = new HashMap<LocalDate, List<Contract>>();
        var candles = new HashMap<String, List<Ohlcv>>();
        int n = 0;
        for (var t : trades) {
            say.accept(++n + " of " + trades.size());
            var e = expiryFor(past, t.day(), s);
            if (e == null) continue;
            if (!contracts.containsKey(e)) contracts.put(e, src.contracts(underlying, e));
            var c = contracts.get(e).stream().filter(x -> x.type().equalsIgnoreCase(t.dir().name()) && x.lot() > 0).min(Comparator.comparingDouble(x -> Math.abs(x.strike() - t.entry()))).orElse(null);
            if (c == null) continue;
            String k = c.key() + "|" + t.day();
            if (!candles.containsKey(k)) candles.put(k, src.minutes(c.key(), t.day()));
            var p = price(t, c, candles.get(k), s, cost);
            if (p != null) out.add(p);
        }
        return out;
    }

    static Result summarize(String key, String symbol, String ruleId, String rule, List<SetupBacktester.Trade> trades, List<Priced> ps) {
        double net = 0, win = 0, loss = 0, peak = 0, dd = 0; int wins = 0;
        for (var p : ps) {
            net += p.netInr(); if (p.netInr() > 0) { win += p.netInr(); wins++; } else loss -= p.netInr();
            peak = Math.max(peak, net); dd = Math.max(dd, peak - net);
        }
        double r = trades.stream().mapToDouble(SetupBacktester.Trade::rNet).sum();
        return new Result(key, symbol, ruleId, rule, "DONE", ps.size() < MIN_TRADES ? "Too few trades to judge" : net > 0 ? "Made money on past option prices" : "Lost money on past option prices",
                trades.size(), ps.size(), wins, net, loss > 0 ? win / loss : null, dd, r, trades.isEmpty() ? null : trades.get(0).day().toString(), trades.isEmpty() ? null : trades.get(trades.size() - 1).day().toString(), Instant.now());
    }

    /** Why this test speaks against letting the rule order by itself on this index, or null. */
    public synchronized String against(String ruleId, String underlyingKey) {
        var r = results.get(underlyingKey);
        return r == null || !"DONE".equals(r.state()) || !Objects.equals(r.ruleId(), ruleId) || r.priced() < MIN_TRADES || r.netInr() > 0 ? null
                : String.format(Locale.ROOT, "Lost INR %.0f per lot over %d trades on past option prices", -r.netInr(), r.priced());
    }

    public synchronized Map<String, Object> status() {
        var m = new LinkedHashMap<String, Object>();
        m.put("running", running); m.put("progress", progress); m.put("rows", new ArrayList<>(results.values())); m.put("minTrades", MIN_TRADES);
        return m;
    }

    private StrategyFinder.Variant ruleOf(String key) { var v = finder.approved(key); return v != null ? v : finder.watch(key); }

    /** The indices whose current rule has no recent test: a finished test counts for a week, a failed one is tried again the next day. */
    private synchronized List<String> due(boolean all) {
        var out = new ArrayList<String>();
        for (String k : strategy.config().underlyings) {
            if (!k.contains("_INDEX|")) continue;
            var v = ruleOf(k); if (v == null) { if (results.remove(k) != null) save(); continue; }
            var r = results.get(k);
            if (all || r == null || !v.id().equals(r.ruleId()) || r.at().plus("DONE".equals(r.state()) ? Duration.ofDays(7) : Duration.ofDays(1)).isBefore(Instant.now())) out.add(k);
        }
        return out;
    }

    /** After the strategy finder has finished: test what it chose. */
    @Scheduled(initialDelay = 240_000, fixedDelay = 600_000)
    public void auto() { try { start(false); } catch (RuntimeException ignored) { } }

    public synchronized boolean start(boolean all) {
        if (running || !"VALID".equals(tokens.cachedValidation()) || "RUNNING".equals(finder.progress().state())) return false;
        var keys = due(all);
        if (keys.isEmpty()) return false;
        running = true; progress = "Starting";
        exec.execute(() -> { try { for (String k : keys) if (!one(k)) break; } finally { running = false; progress = ""; } });
        return true;
    }

    private void save() { try { if (journal != null) journal.save(KEY, new Saved(new ArrayList<>(results.values()))); } catch (RuntimeException ignored) { } }

    /** False = stop the whole run (no access). */
    private boolean one(String key) {
        String sym = strategy.symbolOf(key); var v = ruleOf(key);
        if (v == null) return true;
        Result r; boolean goOn = true;
        try {
            var cfg = strategy.config();
            LocalDate to = LocalDate.now(Candles.IST).minusDays(1);
            progress = sym + ": checking past expiries";
            var past = source.expiries(key);
            if (past.isEmpty()) throw new IllegalStateException("Upstox returned no past expiries");
            progress = sym + ": loading index candles";
            var bars = loader.minutes(key, to.minusMonths(6), to, x -> progress = sym + ": " + x);
            var e = new SetupBacktester.Exec(v.timeStopMinutes(), cfg.squareOffMinute, cfg.slippagePct, cfg.costPerLot / (0.5 * Math.max(1, strategy.lotOf(key))));
            var trades = SetupBacktester.run(key, bars, v.rule(), v.step(), v.maxPerDay(), v.oncePerDirection(), e, 1).trades();
            var ps = run(key, trades, source, settings, CostModel.defaults(), x -> progress = sym + ": option prices for trade " + x);
            r = summarize(key, sym, v.id(), v.label(), trades, ps);
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) { Thread.currentThread().interrupt(); return false; }
            boolean plan = ex instanceof WebClientResponseException w && String.valueOf(w.getResponseBodyAsString()).contains("UDAPI1149");
            goOn = !plan;
            r = new Result(key, sym, v.id(), v.label(), plan ? "NO_ACCESS" : "FAILED", plan ? "Past option prices need the Upstox Plus plan (Upstox, Settings, Plans)" : "Could not run: " + ex.getMessage(),
                    0, 0, 0, 0, null, 0, 0, null, null, Instant.now());
        }
        synchronized (this) { results.put(key, r); save(); }
        return goOn;
    }

    /** Upstox "expired instruments" API (Upstox Plus plan). At most about 150 requests a minute, far below the limit. */
    static final class Upstox implements Source {
        private final WebClient client; private final UpstoxTokenService tokens;
        Upstox(WebClient client, UpstoxTokenService tokens) { this.client = client; this.tokens = tokens; }

        private JsonNode get(java.util.function.Function<org.springframework.web.util.UriBuilder, java.net.URI> uri) throws InterruptedException {
            Thread.sleep(400);
            return client.get().uri(uri).headers(h -> h.setBearerAuth(tokens.requireToken())).retrieve().bodyToMono(JsonNode.class).block(Duration.ofSeconds(30));
        }

        public List<LocalDate> expiries(String underlying) throws InterruptedException {
            return parseExpiries(get(u -> u.path("/v2/expired-instruments/expiries").queryParam("instrument_key", underlying).build()));
        }

        public List<Contract> contracts(String underlying, LocalDate expiry) throws InterruptedException {
            return parseContracts(get(u -> u.path("/v2/expired-instruments/option/contract").queryParam("instrument_key", underlying).queryParam("expiry_date", expiry.toString()).build()));
        }

        public List<Ohlcv> minutes(String contract, LocalDate day) throws InterruptedException {
            var l = new ArrayList<>(AuditData.parse(get(u -> u.pathSegment("v2", "expired-instruments", "historical-candle", contract, "1minute", day.toString(), day.toString()).build())));
            l.sort(Comparator.comparing(Ohlcv::time)); // Upstox sends the newest candle first
            return l;
        }
    }

    static List<LocalDate> parseExpiries(JsonNode r) {
        var out = new TreeSet<LocalDate>();
        if (r != null) for (JsonNode n : r.path("data")) try { out.add(LocalDate.parse(n.asText())); } catch (RuntimeException ignored) { }
        return List.copyOf(out);
    }

    static List<Contract> parseContracts(JsonNode r) {
        var out = new ArrayList<Contract>();
        if (r != null) for (JsonNode n : r.path("data")) {
            String k = n.path("instrument_key").asText(n.path("expired_instrument_key").asText(""));
            if (!k.isBlank() && n.path("strike_price").asDouble() > 0) out.add(new Contract(k, n.path("instrument_type").asText(""), n.path("strike_price").asDouble(), n.path("lot_size").asInt()));
        }
        return out;
    }
}
