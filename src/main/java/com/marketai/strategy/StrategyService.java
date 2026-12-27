package com.marketai.strategy;

import com.marketai.audit.Check;
import com.marketai.audit.Status;
import com.marketai.controller.NseOptionsController;
import com.marketai.upstox.UpstoxTokenService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Runs history tests of the live setup in the background and turns their verdict into audit evidence.
 * Index underlyings in strategy.underlyings are tested automatically once a day; stocks are tested the
 * first time they produce a signal (the audit WARNs "testing" until the result is in).
 */
@Service
public class StrategyService {
    public record Run(String key, String symbol, String state, String message, Instant started, Instant finished, int months) {}

    /** The strategies the dashboard switch offers. One is active at a time. */
    public record Mode(String id, String name, String description, boolean ordersFromApp) {}
    public static final List<Mode> MODES = List.of(
            new Mode("auto", "Auto: best tested", "For NIFTY, BANKNIFTY, SENSEX and 40 liquid F&O stocks, the rule the strategy finder approved: profitable on the training months, on newer months it never saw, and in the newest month. No approved rule = no suggestions there. You approve, the app places the order (NSE).", true),
            new Mode("index-calls", "Index calls: tested first", "Focus on NIFTY, BANKNIFTY and SENSEX, call options only. Suggests only a calls-only rule (scalp, bounce after a fall, range scalp at support) that passed the same strategy-finder tests: training months, unseen months and the newest month. The three indices get extra variants. An index with no passing rule gets no suggestion; its untested rules are followed on paper only.", true),
            new Mode("scalp", "Scalp: calls and shares", "Short-term buys only. A 1-minute breakout above VWAP in an uptrend; buys an index call (delta 0.45-0.65) or, for stocks, the shares (or a call when one lot fits your risk). Target 1.5x the risk, exit within 15 minutes. You approve, the app places the order (NSE).", true),
            new Mode("orb", "Opening-range breakout", "Buy one option (delta 0.40-0.60) when the underlying breaks its 09:15-09:30 range; exits on the underlying. You approve, the app places the order.", true),
            new Mode("debit-spread", "Debit spread (advice)", "Same breakout signal, expressed as a bull call or bear put spread: buy near delta 0.5, sell near the target. Advice only: you place both legs in Upstox.", false),
            new Mode("credit-spread", "Credit spread (advice)", "Same breakout signal, expressed as a bull put or bear call spread: sell about 0.30 delta on the other side, buy a hedge 2 strikes further. Advice only; needs more margin.", false),
            new Mode("momentum", "Premium momentum (old)", "The original rule: EMA 9 above EMA 20 and RSI 55-75 on the option premium. Kept for comparison.", true));
    private record SavedMode(String id) {}
    private final com.marketai.phase4.Journal journal;
    private volatile String mode;

    public String mode() { return mode; }

    /** The name shown on the dashboard for the active strategy. */
    public String modeLabel() { return MODES.stream().filter(m -> m.id().equals(mode)).map(Mode::name).findFirst().orElse(String.valueOf(mode)); }

    public boolean orbFamily() { return !"momentum".equals(mode); }

    public boolean scalp() { return "scalp".equals(mode); }

    /** Auto: best tested, or its index-calls focus. Both use only what the strategy finder approved. */
    public boolean autoFamily() { return "auto".equals(mode) || "index-calls".equals(mode); }

    public boolean indexFocus() { return "index-calls".equals(mode); }

    private record SavedFocus(String id) {}
    private volatile String focus = "indices";

    /** Which group is scanned and suggested: "indices" (NIFTY, BANKNIFTY, SENSEX: call options) or "stocks". One at a time. */
    public String focus() { return focus; }

    public synchronized void setFocus(String id) {
        if (!"indices".equals(id) && !"stocks".equals(id)) throw new IllegalArgumentException("Unknown focus: " + id);
        focus = id;
        try { journal.save("strategy-focus-v1", new SavedFocus(id)); } catch (RuntimeException ignored) { }
    }

    /** True when this underlying belongs to the group that is in focus now. */
    public boolean inFocus(String underlyingKey) {
        boolean index = underlyingKey != null && underlyingKey.contains("_INDEX|");
        return "indices".equals(focus) ? index : !index;
    }

    /** History tests are kept per rule: the scalp and the opening-range breakout are different setups. */
    private String family() { return scalp() ? "scalp" : "orb"; }

    private String id(String key) { return family() + "#" + key; }

    private static String strip(String id) { return id.substring(id.indexOf('#') + 1); }

    private Map<String, Run> currentRuns() {
        var out = new HashMap<String, Run>();
        String f = family() + "#";
        runs.forEach((k, v) -> { if (k.startsWith(f)) out.put(strip(k), v); });
        return out;
    }

    public synchronized void setMode(String id) {
        if (MODES.stream().noneMatch(m -> m.id().equals(id))) throw new IllegalArgumentException("Unknown strategy: " + id);
        mode = id;
        try { journal.save("strategy-mode-v1", new SavedMode(id)); } catch (RuntimeException ignored) { }
    }

    private final StrategyConfig cfg;
    private final HistoryLoader loader;
    private final NseOptionsController catalog;
    private final UpstoxTokenService tokens;
    private final ExecutorService exec = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "strategy-backtest"); t.setDaemon(true); return t; });
    private final Map<String, SetupBacktester.Result> results = new ConcurrentHashMap<>();
    private final Map<String, Run> runs = new ConcurrentHashMap<>();
    private List<NseOptionsController.Contract> indexedFrom;
    private Map<String, NseOptionsController.Contract> byKey = Map.of();
    private Map<String, NseOptionsController.Contract> byUnderlying = Map.of();

    public StrategyService(StrategyConfig cfg, HistoryLoader loader, NseOptionsController catalog, UpstoxTokenService tokens,
                           com.marketai.phase4.Journal journal) {
        this.journal = journal;
        String start = cfg.orb() ? (List.of("debit-spread", "credit-spread", "scalp", "auto").contains(cfg.mode) ? cfg.mode : "orb") : "momentum";
        try { start = journal.load("strategy-mode-v1", SavedMode.class).map(SavedMode::id).filter(id -> MODES.stream().anyMatch(m -> m.id().equals(id))).orElse(start); }
        catch (RuntimeException ignored) { }
        this.mode = start;
        try { journal.load("strategy-focus-v1", SavedFocus.class).map(SavedFocus::id).filter(id -> "indices".equals(id) || "stocks".equals(id)).ifPresent(id -> this.focus = id); }
        catch (RuntimeException ignored) { }
        this.cfg = cfg;
        this.loader = loader;
        this.catalog = catalog;
        this.tokens = tokens;
    }

    public StrategyConfig config() { return cfg; }

    private synchronized void index() {
        var c = catalog.catalog();
        if (c == indexedFrom) return;
        var k = new HashMap<String, NseOptionsController.Contract>(c.size() * 2);
        var u = new HashMap<String, NseOptionsController.Contract>();
        for (var x : c) { k.put(x.key(), x); u.putIfAbsent(x.underlying(), x); }
        byKey = k; byUnderlying = u; indexedFrom = c;
    }

    public NseOptionsController.Contract contract(String optionKey) { index(); return byKey.get(optionKey); }

    public String symbolOf(String underlyingKey) { index(); var c = byUnderlying.get(underlyingKey); return c == null ? underlyingKey : c.symbol(); }

    /** Underlying key for a symbol such as RELIANCE (from the NSE option catalog), or null. */
    public String keyOfSymbol(String symbol) {
        index();
        for (var e : byUnderlying.entrySet()) if (e.getValue().symbol().equalsIgnoreCase(symbol)) return e.getKey();
        return null;
    }

    public int lotOf(String underlyingKey) { index(); var c = byUnderlying.get(underlyingKey); return c == null ? 0 : c.lotSize(); }

    /** All underlyings that have options, for the UI. */
    public List<Map<String, Object>> underlyings() {
        index();
        var out = new ArrayList<Map<String, Object>>();
        byUnderlying.forEach((k, c) -> out.add(Map.of("key", k, "symbol", c.symbol(), "lotSize", c.lotSize(), "index", k.contains("_INDEX|"))));
        out.sort(Comparator.<Map<String, Object>, Boolean>comparing(m -> !(Boolean) m.get("index")).thenComparing(m -> (String) m.get("symbol")));
        return out;
    }

    public boolean start(String key, int months) {
        if (key == null || key.isBlank()) throw new IllegalArgumentException("Choose an underlying");
        int m = Math.max(1, Math.min(24, months));
        String id = id(key);
        boolean sc = scalp();
        var cur = runs.get(id);
        if (cur != null && (cur.state().equals("QUEUED") || cur.state().equals("RUNNING"))) return false;
        runs.put(id, new Run(key, symbolOf(key), "QUEUED", "Waiting for the previous test", Instant.now(), null, m));
        exec.execute(() -> run(key, id, sc, m));
        return true;
    }

    private void run(String key, String id, boolean scalp, int months) {
        String sym = symbolOf(key);
        Instant started = Instant.now();
        try {
            runs.put(id, new Run(key, sym, "RUNNING", "Starting", started, null, months));
            LocalDate to = LocalDate.now(com.marketai.audit.Candles.IST).minusDays(1);
            var bars = loader.minutes(key, to.minusMonths(months), to, msg -> runs.put(id, new Run(key, sym, "RUNNING", msg, started, null, months)));
            if (bars.isEmpty()) throw new IllegalStateException("Upstox returned no candles for " + sym);
            int lot = Math.max(1, lotOf(key));
            double costPoints = cfg.costPerLot / (0.5 * lot); // charges per lot converted to underlying points at delta 0.5
            SetupBacktester.Result result;
            if (scalp) {
                if (!key.contains("_INDEX|")) costPoints = Math.max(costPoints, shareCostPoints(bars.get(bars.size() - 1).close()));
                var exec = new SetupBacktester.Exec(cfg.scalpTimeStopMinutes, cfg.squareOffMinute, cfg.slippagePct, costPoints);
                var p = cfg.scalp;
                result = SetupBacktester.run(key, bars, (c, d, n) -> ScalpSetup.evaluate(c, n, p, cfg.scalpFilters, cfg.scalpExtra), 1, cfg.scalpMaxPerUnderlying, false, exec, cfg.minTrades);
            } else {
                var exec = new SetupBacktester.Exec(cfg.timeStopMinutes, cfg.squareOffMinute, cfg.slippagePct, costPoints);
                result = SetupBacktester.run(key, bars, cfg.params, exec, cfg.minTrades);
            }
            results.put(id, result);
            runs.put(id, new Run(key, sym, "DONE", "Finished: " + bars.size() + " one-minute candles", started, Instant.now(), months));
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            runs.put(id, new Run(key, sym, "FAILED", String.valueOf(e.getMessage()), started, Instant.now(), months));
        }
    }

    /** Intraday share charges per share, in price points, for a trade the size of the risk capital. */
    double shareCostPoints(double price) {
        if (!(price > 0)) return 0;
        int qty = (int) Math.max(1, Math.floor(cfg.shareCapital / price));
        return com.marketai.audit.CostModel.equityIntraday().roundTrip(price, price, qty) / qty;
    }

    /** Daily automatic tests for the configured index underlyings (after login). */
    @Scheduled(initialDelay = 90_000, fixedDelay = 3_600_000)
    public void autoTest() {
        if (!orbFamily() || autoFamily() || !"VALID".equals(tokens.cachedValidation())) return; // auto mode: the strategy finder tests
        for (String k : cfg.underlyings) {
            var r = runs.get(id(k));
            boolean stale = r == null
                    || r.state().equals("FAILED") && retryDue(r)
                    || r.state().equals("DONE") && r.finished().plus(Duration.ofHours(20)).isBefore(Instant.now());
            if (stale) start(k, cfg.backtestMonths);
        }
    }

    private static boolean retryDue(Run r) { return r.finished() == null || r.finished().plus(Duration.ofMinutes(30)).isBefore(Instant.now()); }

    public SetupBacktester.Result result(String key) { return results.get(id(key)); }

    /** Test runs of the active strategy's rule, by underlying key. */
    public Map<String, Run> runs() { return Map.copyOf(currentRuns()); }

    /** Finished tests of the active strategy's rule, by underlying key. */
    public Map<String, SetupBacktester.Result> results() {
        var out = new HashMap<String, SetupBacktester.Result>();
        String f = family() + "#";
        results.forEach((k, v) -> { if (k.startsWith(f)) out.put(strip(k), v); });
        return out;
    }

    /** History evidence for the audit's HISTORY/setup-backtest check. */
    public Check evidence(String underlyingKey) {
        var r = results.get(id(underlyingKey));
        var run = runs.get(id(underlyingKey));
        if (r == null) {
            if (run == null || run.state().equals("FAILED") && retryDue(run)) {
                try { start(underlyingKey, cfg.backtestMonths); } catch (RuntimeException ignored) { }
                return Check.warn("HISTORY", "setup-backtest", "This setup has not been tested on " + symbolOf(underlyingKey)
                        + " yet; a " + cfg.backtestMonths + "-month test has started" + (run != null ? " (last attempt failed: " + run.message() + ")" : ""));
            }
            if (run.state().equals("FAILED"))
                return Check.warn("HISTORY", "setup-backtest", "History test for " + symbolOf(underlyingKey) + " failed (" + run.message() + "); retrying in 30 minutes");
            return Check.warn("HISTORY", "setup-backtest", "Testing this setup on " + cfg.backtestMonths + " months of " + symbolOf(underlyingKey) + " history: " + run.message());
        }
        var a = r.all();
        String text = String.format(Locale.ROOT, (scalp() ? "1-minute scalp" : "Opening-range breakout") + " on %s, %s to %s: %d trades, win rate %.0f%%, %.2fR per trade after costs, profit factor %.2f, worst drawdown %.1fR. %s",
                symbolOf(underlyingKey), r.from(), r.to(), a.trades(), a.winRatePct(), a.avgR(), a.profitFactor(), a.maxDrawdownR(), r.verdictReason());
        Status s = switch (r.verdict()) { case "PASS" -> Status.PASS; case "BLOCK" -> Status.BLOCK; default -> Status.WARN; };
        return new Check("HISTORY", "setup-backtest", s, text);
    }
}
