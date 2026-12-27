package com.marketai.strategy;

import com.marketai.audit.Check;
import com.marketai.audit.Ohlcv;
import com.marketai.audit.Status;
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
 * Finds, per index, the rule variant with a tested edge, without fooling itself:
 *  1. Loads months of 1-minute candles once and replays every variant in {@link #GRID} (scalp and
 *     opening-range breakout, with different targets, time limits and filters), after charges.
 *  2. Splits the trading days: the older two thirds TRAIN, the newest third is UNSEEN.
 *  3. Picks ONE variant using the training days only (highest avgR x sqrt(trades), with enough trades, a
 *     positive average and profit factor >= 1.15).
 *  4. Approves it only if it is also profitable on the unseen days (avgR > 0, profit factor >= 1.10, enough
 *     trades). No second chances: if the training winner fails, nothing is approved for that index.
 * Runs by itself once a day after login. "Auto: best tested" mode trades only approved variants. No approval = no suggestions on that index.
 */
@Service
public class StrategyFinder {
    /**
     * One rule variant. family: scalp, bounce and range (buy calls only), orb, vwap, pdbreak, gap (calls or puts).
     * step = how often the rule is asked (1 or 5 minutes); multiPerDay = more than one trade a day allowed.
     */
    public record Variant(String id, String family, String label, int timeStopMinutes, double targetR,
                          SetupBacktester.Rule rule, int step, int maxPerDay, boolean oncePerDirection) {
        public boolean multiPerDay() { return !oncePerDirection; }
        public boolean callsOnly() { return "scalp".equals(family) || "bounce".equals(family) || "range".equals(family); }
    }

    public record Score(String variantId, String label, SetupBacktester.Stats train, SetupBacktester.Stats unseen, SetupBacktester.Stats lastMonth, double trainScore, List<Double> folds) {
        public Score(String variantId, String label, SetupBacktester.Stats train, SetupBacktester.Stats unseen, SetupBacktester.Stats lastMonth, double trainScore) {
            this(variantId, label, train, unseen, lastMonth, trainScore, null);
        }
    }

    /** Rolling check: the whole history in this many equal periods, oldest first; a rule must have made money in most of them, not in one lucky stretch. */
    public static final int FOLDS = 4, MIN_GOOD_FOLDS = 3;
    /** The worst fall from a peak on the unseen months, in R. */
    public static final double MAX_UNSEEN_DRAWDOWN_R = 10;

    /** Average R per trade in each period (0 when a period had no trades). Pure. */
    static List<Double> folds(List<SetupBacktester.Trade> trades, LocalDate from, LocalDate to) {
        if (from == null || to == null || !to.isAfter(from)) return List.of();
        double span = java.time.temporal.ChronoUnit.DAYS.between(from, to) + 1;
        double[] sum = new double[FOLDS]; int[] n = new int[FOLDS];
        for (var t : trades) {
            int i = Math.max(0, Math.min(FOLDS - 1, (int) (java.time.temporal.ChronoUnit.DAYS.between(from, t.day()) / span * FOLDS)));
            sum[i] += t.rNet(); n[i]++;
        }
        var out = new ArrayList<Double>();
        for (int i = 0; i < FOLDS; i++) out.add(n[i] == 0 ? 0.0 : Math.round(sum[i] / n[i] * 1000) / 1000.0);
        return out;
    }

    /** Outcome for one index. approved is null when no variant passed. */
    public record Outcome(String key, String symbol, LocalDate from, LocalDate cutoff, LocalDate to, int variantsTried,
                          String approvedId, String approvedLabel, SetupBacktester.Stats approvedTrain, SetupBacktester.Stats approvedUnseen,
                          String verdict, List<Score> top, Instant ranAt,
                          String watchId, String watchLabel,
                          String callsId, String callsLabel, SetupBacktester.Stats callsTrain, SetupBacktester.Stats callsUnseen,
                          Score scalpOld, Score scalpNew) {}

    public record Progress(String state, String message, Instant started, Instant finished) {}

    private record Saved(List<Outcome> outcomes) {}

    /** Stricter since the search is large: more unseen trades, a higher unseen profit factor, and the newest month alone must be positive. */
    public static final int MIN_TRAIN_TRADES = 25, MIN_UNSEEN_TRADES = 15, MIN_LAST_MONTH_TRADES = 3, LAST_MONTH_SESSIONS = 21;
    public static final double MIN_TRAIN_PF = 1.20, MIN_UNSEEN_PF = 1.15;
    private static final String KEY = "strategy-finder-v1";

    public static final List<Variant> GRID = grid();
    /** Extra rules tested for the three indices only: shallower and deeper falls, shorter and longer ranges, and the retest and put rules. */
    public static final List<Variant> INDEX_EXTRA = indexExtra();
    /** Everything tested for an index: the shared grid plus the extra calls-only rules. */
    public static final List<Variant> INDEX_GRID = indexGrid();

    /** A rejected rule that still made money on the unseen months is followed on paper only ("watch" tier). Never suggested, never traded. */
    public static final int MIN_WATCH_UNSEEN_TRADES = 10;
    public static final double MIN_WATCH_UNSEEN_PF = 1.0;

    /** 40 of the most liquid NSE F&O stocks (editable: strategy.finder.stocks). Names the NSE catalog does not have are skipped. */
    public static final String DEFAULT_STOCKS = "RELIANCE,HDFCBANK,ICICIBANK,SBIN,INFY,TCS,AXISBANK,KOTAKBANK,BHARTIARTL,LT,ITC,BAJFINANCE,MARUTI,M&M,SUNPHARMA,"
            + "HINDUNILVR,ASIANPAINT,TITAN,ULTRACEMCO,NTPC,POWERGRID,ONGC,COALINDIA,TATASTEEL,JSWSTEEL,HCLTECH,WIPRO,TECHM,BAJAJFINSV,ADANIPORTS,"
            + "HINDALCO,GRASIM,DRREDDY,CIPLA,EICHERMOT,HEROMOTOCO,BPCL,INDUSINDBK,TRENT,BANKBARODA";

    /** Fixed untested rules followed on paper for an index that has no approved rule and no watch rule (second tier). */
    public static final List<String> SECOND_TIER_IDS = List.of("bounce-d6-t1.5", "range-l30-t1.0", "scalp2-t1.5-m15-b5"); // the original scalp rule (SCALP_OLD_ID) was dropped on 24 Dec: 9 paper trades, -8.85R

    /** Everything the finder tests: the configured indices plus the stocks it can find in the NSE catalog. */
    public List<String> universe() {
        var out = new ArrayList<String>(cfg.underlyings);
        for (String sym : stockSymbols) { String k = strategy.keyOfSymbol(sym); if (k != null && !out.contains(k)) out.add(k); }
        return out;
    }

    /** Underlyings with an approved variant (used by the live feed and the scanner). */
    public List<String> approvedKeys() {
        var out = new ArrayList<String>();
        outcomes.forEach((k, o) -> { if (o.approvedId() != null && variant(o.approvedId()) != null) out.add(k); });
        return out;
    }

    private static List<Variant> grid() {
        var out = new ArrayList<Variant>();
        var base = ScalpSetup.Params.defaults();
        for (double tr : new double[]{1.5, 2.0, 2.5})
            for (int ts : new int[]{15, 30})
                for (boolean trend : new boolean[]{false, true})
                    for (boolean skip : new boolean[]{false, true})
                        for (int bars : new int[]{5, 10}) {
                            var p = new ScalpSetup.Params(base.startMinute(), base.latestEntryMinute(), base.emaFast(), base.emaSlow(), bars,
                                    base.atrBars(), base.minStopAtr(), base.maxStopAtr(), tr, base.maxExtensionAtr(), base.minVolumeRatio(), base.validSeconds());
                            var f = new ScalpSetup.Filters(trend, skip ? 11 * 60 + 30 : 0, skip ? 13 * 60 + 30 : 0);
                            String id = String.format(Locale.ROOT, "scalp-t%.1f-m%d-b%d%s%s", tr, ts, bars, trend ? "-trend" : "", skip ? "-nomid" : "");
                            String label = String.format(Locale.ROOT, "Scalp (calls): %d-min breakout, target %.1fx, out in %d min%s%s",
                                    bars, tr, ts, trend ? ", with 5-min trend" : "", skip ? ", no 11:30-13:30" : "");
                            out.add(new Variant(id, "scalp", label, ts, tr, (c, d, n) -> ScalpSetup.evaluate(c, n, p, f), 1, 3, false));
                        }
        // Revised scalp (v2): same breakout, plus the 5-minute trend, a strong breakout candle and an EMA-based stretch limit. Tested beside the original.
        for (double tr : new double[]{1.0, 1.5})
            for (int ts : new int[]{10, 15})
                for (boolean skip : new boolean[]{false, true}) {
                    var p = new ScalpSetup.Params(base.startMinute(), base.latestEntryMinute(), base.emaFast(), base.emaSlow(), 5,
                            base.atrBars(), base.minStopAtr(), base.maxStopAtr(), tr, base.maxExtensionAtr(), base.minVolumeRatio(), base.validSeconds());
                    var f = new ScalpSetup.Filters(true, skip ? 11 * 60 + 30 : 0, skip ? 13 * 60 + 30 : 0);
                    var ex = ScalpSetup.Extra.revised();
                    String id = String.format(Locale.ROOT, "scalp2-t%.1f-m%d-b5%s", tr, ts, skip ? "-nomid" : "");
                    String label = String.format(Locale.ROOT, "Scalp revised (calls): 5-min breakout, strong candle, 5-min trend, target %.1fx, out in %d min%s",
                            tr, ts, skip ? ", no 11:30-13:30" : "");
                    out.add(new Variant(id, "scalp", label, ts, tr, (c, d, n) -> ScalpSetup.evaluate(c, n, p, f, ex), 1, 3, false));
                }
        var ob = OrbSetup.Params.defaults();
        for (double tr : new double[]{1.5, 2.0, 3.0})
            for (int ts : new int[]{60, 120})
                for (double buf : new double[]{0.10, 0.25}) {
                    var p = new OrbSetup.Params(ob.orMinutes(), ob.latestEntryMinute(), buf, ob.minOrRatio(), ob.maxOrRatio(),
                            ob.minStopAtr(), ob.maxStopAtr(), tr, ob.trendFilter());
                    String id = String.format(Locale.ROOT, "orb-t%.1f-m%d-x%.2f", tr, ts, buf);
                    String label = String.format(Locale.ROOT, "Opening-range breakout (calls/puts): target %.1fx, out in %d min, buffer %.2fx", tr, ts, buf);
                    out.add(new Variant(id, "orb", label, ts, tr, (c, d, n) -> OrbSetup.evaluate(c, d, n, p), 5, 2, true));
                }
        for (double tr : new double[]{1.5, 2.0})
            for (int ts : new int[]{30, 60}) {
                var p = new MoreSetups.VwapParams(tr, 9 * 60 + 45, 14 * 60 + 30, 1.5, 0.8, 3.0);
                out.add(new Variant(String.format(Locale.ROOT, "vwap-t%.1f-m%d", tr, ts), "vwap",
                        String.format(Locale.ROOT, "VWAP pullback (calls/puts): target %.1fx, out in %d min", tr, ts), ts, tr,
                        (c, d, n) -> MoreSetups.vwapPullback(c, n, p), 1, 2, false));
            }
        for (double drop : new double[]{6, 10})
            for (double tr : new double[]{1.5, 2.0}) {
                var p = new MoreSetups.BounceParams(tr, 9 * 60 + 45, 14 * 60 + 30, drop, 0.8, drop + 4);
                out.add(new Variant(String.format(Locale.ROOT, "bounce-d%.0f-t%.1f", drop, tr), "bounce",
                        String.format(Locale.ROOT, "Bounce after a fall (calls): back above VWAP after a %.0fx-range drop, target %.1fx, out in 30 min", drop, tr), 30, tr,
                        (c, d, n) -> MoreSetups.bounce(c, n, p), 1, 2, false));
            }
        for (int look : new int[]{30, 45})
            for (double tr : new double[]{1.0, 1.5}) {
                var p = new MoreSetups.RangeParams(tr, 10 * 60, 14 * 60 + 30, look, 2, 4, 15, 0.5);
                out.add(new Variant(String.format(Locale.ROOT, "range-l%d-t%.1f", look, tr), "range",
                        String.format(Locale.ROOT, "Range scalp at support (calls): %d-minute range, target %.1fx, out in 20 min", look, tr), 20, tr,
                        (c, d, n) -> MoreSetups.rangeSupport(c, n, p), 1, 2, false));
            }
        for (double tr : new double[]{1.5, 2.0, 3.0})
            for (int ts : new int[]{60, 120}) {
                var p = new MoreSetups.BreakParams(tr, 9 * 60 + 30, 14 * 60 + 30, 0.10, 0.5, 2.0);
                out.add(new Variant(String.format(Locale.ROOT, "pdbreak-t%.1f-m%d", tr, ts), "pdbreak",
                        String.format(Locale.ROOT, "Previous-day high/low break (calls/puts): target %.1fx, out in %d min", tr, ts), ts, tr,
                        (c, d, n) -> MoreSetups.previousDayBreak(c, d, n, p), 5, 2, true));
            }
        for (double tr : new double[]{1.5, 2.0})
            for (int ts : new int[]{60, 120}) {
                var p = new MoreSetups.GapParams(tr, 0.4, 15, 13 * 60 + 30, 2.5);
                out.add(new Variant(String.format(Locale.ROOT, "gap-t%.1f-m%d", tr, ts), "gap",
                        String.format(Locale.ROOT, "Gap reversal toward yesterday's close (calls/puts): target %.1fx, out in %d min", tr, ts), ts, tr,
                        (c, d, n) -> MoreSetups.gapReversal(c, d, n, p), 5, 1, true));
            }
        return List.copyOf(out);
    }

    private static List<Variant> indexExtra() {
        var out = new ArrayList<Variant>();
        for (double drop : new double[]{4, 8})
            for (double tr : new double[]{1.5, 2.0}) {
                var p = new MoreSetups.BounceParams(tr, 9 * 60 + 45, 14 * 60 + 30, drop, 0.8, drop + 4);
                out.add(new Variant(String.format(Locale.ROOT, "bounce-d%.0f-t%.1f", drop, tr), "bounce",
                        String.format(Locale.ROOT, "Bounce after a fall (calls): back above VWAP after a %.0fx-range drop, target %.1fx, out in 30 min", drop, tr), 30, tr,
                        (c, d, n) -> MoreSetups.bounce(c, n, p), 1, 2, false));
            }
        for (int look : new int[]{20, 60})
            for (double tr : new double[]{1.0, 1.5}) {
                var p = new MoreSetups.RangeParams(tr, 10 * 60, 14 * 60 + 30, look, 2, 4, 15, 0.5);
                out.add(new Variant(String.format(Locale.ROOT, "range-l%d-t%.1f", look, tr), "range",
                        String.format(Locale.ROOT, "Range scalp at support (calls): %d-minute range, target %.1fx, out in 20 min", look, tr), 20, tr,
                        (c, d, n) -> MoreSetups.rangeSupport(c, n, p), 1, 2, false));
            }
        // Newer ideas, tested beside the rest. They keep their own ids, so no older rule's record is touched.
        for (double tr : new double[]{1.5, 2.0}) {
            var p = new MoreSetups.RetestParams(tr, 9 * 60 + 50, 14 * 60 + 30, 20, 0.8, 3.0);
            out.add(new Variant(String.format(Locale.ROOT, "retest-t%.1f", tr), "retest",
                    String.format(Locale.ROOT, "Breakout and retest (calls/puts): target %.1fx, out in 30 min", tr), 30, tr, (c, d, n) -> MoreSetups.retest(c, n, p), 1, 2, false));
        }
        for (double tr : new double[]{1.0, 1.5}) {
            var p = new MoreSetups.RangeParams(tr, 10 * 60, 14 * 60 + 30, 30, 2, 4, 15, 0.5);
            out.add(new Variant(String.format(Locale.ROOT, "rangepe-l30-t%.1f", tr), "rangepe",
                    String.format(Locale.ROOT, "Range scalp at resistance (puts): 30-minute range, target %.1fx, out in 20 min", tr), 20, tr, (c, d, n) -> MoreSetups.rangeResistance(c, n, p), 1, 2, false));
        }
        for (double drop : new double[]{6, 10}) {
            var p = new MoreSetups.BounceParams(1.5, 9 * 60 + 45, 14 * 60 + 30, drop, 0.8, drop + 4);
            out.add(new Variant(String.format(Locale.ROOT, "fade-d%.0f-t1.5", drop), "fade",
                    String.format(Locale.ROOT, "Fade after a rally (puts): back below VWAP after a %.0fx-range rise, target 1.5x, out in 30 min", drop), 30, 1.5, (c, d, n) -> MoreSetups.fade(c, n, p), 1, 2, false));
        }
        return List.copyOf(out);
    }

    private static List<Variant> indexGrid() {
        var all = new ArrayList<Variant>(GRID);
        all.addAll(INDEX_EXTRA);
        return List.copyOf(all);
    }

    /** The rules tested for this underlying: indices get the extra calls-only rules. */
    public static List<Variant> gridFor(String key) { return key != null && key.contains("_INDEX|") ? INDEX_GRID : GRID; }

    public static Variant variant(String id) {
        for (Variant v : INDEX_GRID) if (v.id().equals(id)) return v;
        var dyn = DYNAMIC.get(id);
        if (dyn != null) return dyn;
        return null;
    }

    private final StrategyConfig cfg;
    private final HistoryLoader loader;
    private final StrategyService strategy;
    private final UpstoxTokenService tokens;
    private final com.marketai.phase4.Journal journal;
    private final ExecutorService exec = Executors.newSingleThreadExecutor(r -> { var t = new Thread(r, "strategy-finder"); t.setDaemon(true); return t; });
    private final Map<String, Outcome> outcomes = new ConcurrentHashMap<>();
    private volatile Progress progress = new Progress("IDLE", "Not run yet", null, null);

    private final List<String> stockSymbols;

    public StrategyFinder(StrategyConfig cfg, HistoryLoader loader, StrategyService strategy, UpstoxTokenService tokens,
                          com.marketai.phase4.Journal journal,
                          @org.springframework.beans.factory.annotation.Value("${strategy.finder.stocks:" + DEFAULT_STOCKS + "}") String stocks) {
        this.cfg = cfg; this.loader = loader; this.strategy = strategy; this.tokens = tokens; this.journal = journal;
        var l = new ArrayList<String>();
        for (String x : stocks.split(",")) if (!x.isBlank()) l.add(x.trim().toUpperCase(Locale.ROOT));
        this.stockSymbols = List.copyOf(l);
        try { journal.load(KEY, Saved.class).ifPresent(s -> s.outcomes().forEach(o -> outcomes.put(o.key(), o))); } catch (RuntimeException ignored) { }
        outcomes.values().stream().map(Outcome::ranAt).filter(Objects::nonNull).max(Comparator.naturalOrder())
                .ifPresent(t -> progress = new Progress("DONE", "Last run (saved results)", t, t));
    }

    public Progress progress() { return progress; }

    public List<Outcome> outcomes() {
        var l = new ArrayList<>(outcomes.values());
        l.sort(Comparator.comparing(Outcome::symbol));
        return l;
    }

    /** Underlyings with a watch rule (rejected, but positive on the unseen months), approved ones excluded. Paper only. */
    public List<String> watchKeys() {
        var out = new ArrayList<String>();
        outcomes.forEach((k, o) -> { if (o.approvedId() == null && o.watchId() != null && variant(o.watchId()) != null) out.add(k); });
        return out;
    }

    /** The watch rule for an underlying, or null. */
    public Variant watch(String key) {
        var o = outcomes.get(key);
        return o == null || o.approvedId() != null || o.watchId() == null ? null : variant(o.watchId());
    }

    /** The fixed second-tier rules that exist in the grid. */
    public static List<Variant> secondTier() {
        var out = new ArrayList<Variant>();
        for (String id : SECOND_TIER_IDS) { var v = variant(id); if (v != null) out.add(v); }
        return out;
    }

    /** The latest finder result for an underlying, or null. */
    public Outcome outcome(String key) { return outcomes.get(key); }

    /** The approved variant for an underlying, or null. */
    public Variant approved(String key) {
        var o = outcomes.get(key);
        return o == null || o.approvedId() == null ? null : variant(o.approvedId());
    }

    public synchronized boolean start() {
        if (progress.state().equals("RUNNING")) return false;
        progress = new Progress("RUNNING", "Starting", Instant.now(), null);
        exec.execute(this::runAll);
        return true;
    }

    /** Runs automatically in the background after login: when there is no result, or it is older than 20 hours (so once a day). */
    @Scheduled(initialDelay = 150_000, fixedDelay = 1_800_000)
    public void autoRun() {
        if (!"VALID".equals(tokens.cachedValidation()) || progress.state().equals("RUNNING")) return;
        boolean stale = outcomes.isEmpty() || outcomes.values().stream().anyMatch(o -> o.ranAt() == null || o.ranAt().plus(Duration.ofHours(20)).isBefore(Instant.now()))
                || !outcomes.keySet().containsAll(universe())
                || outcomes.values().stream().anyMatch(o -> o.variantsTried() != gridFor(o.key()).size()); // new rule types were added: test them
        if (stale) start();
    }

    private void runAll() {
        Instant started = progress.started();
        try {
            LocalDate to = LocalDate.now(com.marketai.audit.Candles.IST).minusDays(1);
            int months = cfg.backtestMonths;
            var keys = universe();
            int k = 0;
            for (String key : keys) {
                k++;
                String sym = strategy.symbolOf(key);
                String where = sym + " (" + k + " of " + keys.size() + ")";
                progress = new Progress("RUNNING", where + ": loading " + months + " months of candles", started, null);
                List<Ohlcv> bars;
                try { bars = loader.minutes(key, to.minusMonths(months), to, msg -> progress = new Progress("RUNNING", where + ": " + msg, started, null)); }
                catch (InterruptedException ie) { throw ie; }
                catch (Exception ex) { progress = new Progress("RUNNING", where + ": candles failed (" + ex.getMessage() + "), skipped", started, null); continue; }
                if (bars.isEmpty()) continue;
                int lot = Math.max(1, strategy.lotOf(key));
                double costPoints = cfg.costPerLot / (0.5 * lot);
                boolean stock = !key.contains("_INDEX|");
                double slip = stock ? cfg.slippagePct * 2 : cfg.slippagePct; // stock options: wider spreads
                var o = search(key, sym, bars, cfg.squareOffMinute, slip, costPoints, cfg.scalpMaxPerUnderlying,
                        (i, n) -> progress = new Progress("RUNNING", String.format(Locale.ROOT, "%s: variant %d of %d", where, i, n), started, null));
                outcomes.put(key, o);
                save();
            }
            progress = new Progress("DONE", "Finished " + Instant.now(), started, Instant.now());
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            progress = new Progress("FAILED", String.valueOf(e.getMessage()), started, Instant.now());
        }
    }

    private void save() {
        try { journal.save(KEY, new Saved(new ArrayList<>(outcomes.values()))); } catch (RuntimeException ignored) { }
    }

    public interface Tick { void at(int i, int n); }

    /** The dates a test is split on: training before the cutoff, unseen after it, and the newest month alone. */
    public record Window(LocalDate from, LocalDate cutoff, LocalDate to, LocalDate lastMonth) {}

    public static Window window(List<Ohlcv> bars) {
        var days = new TreeSet<LocalDate>();
        for (Ohlcv b : bars) days.add(com.marketai.audit.Candles.day(b.time()));
        var dayList = new ArrayList<>(days);
        if (dayList.isEmpty()) return new Window(null, null, null, null);
        return new Window(dayList.get(0),
                dayList.get(Math.min(dayList.size() - 1, (int) Math.floor(dayList.size() * 2.0 / 3))),
                dayList.get(dayList.size() - 1),
                dayList.get(Math.max(0, dayList.size() - LAST_MONTH_SESSIONS)));
    }

    /** One rule on one underlying: trades split into training, unseen and newest month, after charges. */
    public static Score evaluate(String key, List<Ohlcv> bars, Variant v, int squareOffMinute, double slippagePct, double costPoints,
                                 LocalDate cutoff, LocalDate lastMonth) {
        var e = new SetupBacktester.Exec(v.timeStopMinutes(), squareOffMinute, slippagePct, costPoints);
        SetupBacktester.Result r = SetupBacktester.run(key, bars, v.rule(), v.step(), v.maxPerDay(), v.oncePerDirection(), e, 1);
        var train = new ArrayList<SetupBacktester.Trade>();
        var unseen = new ArrayList<SetupBacktester.Trade>();
        for (var t : r.trades()) (t.day().isBefore(cutoff) ? train : unseen).add(t);
        var ts = SetupBacktester.Stats.of(train);
        var us = SetupBacktester.Stats.of(unseen);
        var lm = SetupBacktester.Stats.of(r.trades().stream().filter(t -> !t.day().isBefore(lastMonth)).toList());
        double score = ts.trades() >= MIN_TRAIN_TRADES && ts.avgR() > 0 && ts.profitFactor() >= MIN_TRAIN_PF
                ? ts.avgR() * Math.sqrt(ts.trades()) : Double.NEGATIVE_INFINITY;
        return new Score(v.id(), v.label(), ts, us, lm, score, folds(r.trades(), r.from(), r.to()));
    }

    /** The original scalp rule, the one Scalp mode and the second tier have used so far. */
    public static final String SCALP_OLD_ID = "scalp-t1.5-m15-b5";

    static Score scalpOld(List<Score> scores) { return scores.stream().filter(s -> SCALP_OLD_ID.equals(s.variantId())).findFirst().orElse(null); }

    /** The best revised scalp on the training months (ties: the one listed first), so the pick never looks at the unseen months. */
    static Score scalpNew(List<Score> scores) {
        Score best = null;
        for (Score s : scores) {
            if (!s.variantId().startsWith("scalp2-")) continue;
            if (best == null || s.train().avgR() > best.train().avgR()) best = s;
        }
        return best;
    }

    /** The search for one underlying. Static and pure so it can be tested. */
    public static Outcome search(String key, String symbol, List<Ohlcv> bars, int squareOffMinute, double slippagePct, double costPoints,
                                 int scalpMaxPerDay, Tick tick) {
        var days = new TreeSet<LocalDate>();
        for (Ohlcv b : bars) days.add(com.marketai.audit.Candles.day(b.time()));
        var dayList = new ArrayList<>(days);
        LocalDate from = dayList.isEmpty() ? null : dayList.get(0), to = dayList.isEmpty() ? null : dayList.get(dayList.size() - 1);
        LocalDate cutoff = dayList.isEmpty() ? null : dayList.get(Math.min(dayList.size() - 1, (int) Math.floor(dayList.size() * 2.0 / 3)));
        LocalDate lastMonth = dayList.isEmpty() ? null : dayList.get(Math.max(0, dayList.size() - LAST_MONTH_SESSIONS));
        var scores = new ArrayList<Score>();
        int i = 0;
        var grid = gridFor(key);
        for (Variant v : grid) {
            if (tick != null) tick.at(++i, grid.size());
            scores.add(evaluate(key, bars, v, squareOffMinute, slippagePct, costPoints, cutoff, lastMonth));
        }
        scores.sort(Comparator.comparingDouble(Score::trainScore).reversed()
                .thenComparing(Comparator.comparingDouble((Score s) -> s.train().avgR()).reversed()));
        var top = List.copyOf(scores.subList(0, Math.min(5, scores.size())));
        var d = decide(scores, symbol, grid.size());
        // Index-calls focus: the best rule among calls-only rules, judged by exactly the same bar.
        var callsOnly = scores.stream().filter(sc -> { var v = variant(sc.variantId()); return v != null && v.callsOnly(); }).toList();
        var c = decide(callsOnly, symbol, grid.size());
        return new Outcome(key, symbol, from, cutoff, to, grid.size(), d.approvedId, d.approvedLabel, d.train, d.unseen, d.verdict, top, Instant.now(),
                d.watchId, d.watchLabel, c.approvedId, c.approvedLabel, c.approvedId == null ? null : c.train, c.approvedId == null ? null : c.unseen,
                scalpOld(scores), scalpNew(scores));
    }

    private static final class Decision {
        String approvedId, approvedLabel, watchId, watchLabel, verdict;
        SetupBacktester.Stats train, unseen;
    }

    /** The approval bar applied to a sorted list of scores: the best on training must hold up on the unseen months and in the newest month. */
    private static Decision decide(List<Score> scores, String symbol, int tried) { return decide(scores, symbol, tried, 0); }

    /** pfExtra raises the unseen profit-factor bar (the more rules were tried, the more luck is expected). */
    private static Decision decide(List<Score> scores, String symbol, int tried, double pfExtra) {
        var d = new Decision();
        Score best = scores.isEmpty() ? null : scores.get(0);
        if (best == null || best.trainScore() == Double.NEGATIVE_INFINITY) {
            d.verdict = "No variant made money on the training months (" + tried + " tried). No suggestions on " + symbol + ".";
            return d;
        }
        var at = best.train(); var au = best.unseen(); var lm = best.lastMonth();
        d.train = at; d.unseen = au;
        boolean unseenOk = au.trades() >= MIN_UNSEEN_TRADES && au.avgR() > 0 && au.profitFactor() >= MIN_UNSEEN_PF + pfExtra;
        long goodFolds = best.folds() == null || best.folds().isEmpty() ? FOLDS : best.folds().stream().filter(x -> x > 0).count();
        boolean steady = goodFolds >= MIN_GOOD_FOLDS && au.maxDrawdownR() <= MAX_UNSEEN_DRAWDOWN_R;
        boolean lastOk = lm.trades() >= MIN_LAST_MONTH_TRADES && lm.avgR() > 0;
        if (!(unseenOk && lastOk && steady) && au.trades() >= MIN_WATCH_UNSEEN_TRADES && au.avgR() > 0 && au.profitFactor() >= MIN_WATCH_UNSEEN_PF) {
            d.watchId = best.variantId(); d.watchLabel = best.label();
        }
        if (unseenOk && !lastOk) {
            d.verdict = String.format(Locale.ROOT, "Rejected: good on the unseen months, but the newest month alone was not positive (%.2fR x %d; needs > 0 and %d+ trades). No suggestions on %s.",
                    lm.avgR(), lm.trades(), MIN_LAST_MONTH_TRADES, symbol);
        } else if (unseenOk && !steady) {
            d.verdict = String.format(Locale.ROOT, "Rejected: not steady enough. It made money in %d of %d periods (needs %d) and its worst fall on the unseen months was %.1fR (limit %.0fR). No suggestions on %s.",
                    goodFolds, FOLDS, MIN_GOOD_FOLDS, au.maxDrawdownR(), MAX_UNSEEN_DRAWDOWN_R, symbol);
        } else if (unseenOk) {
            d.approvedId = best.variantId(); d.approvedLabel = best.label();
            d.verdict = String.format(Locale.ROOT, "Approved: profitable on training (%.2fR x %d), on the unseen months (%.2fR x %d, profit factor %.2f) and in the newest month alone (%.2fR x %d).",
                    at.avgR(), at.trades(), au.avgR(), au.trades(), au.profitFactor(), lm.avgR(), lm.trades());
        } else {
            d.verdict = String.format(Locale.ROOT, "Rejected: the training winner did not hold up on the unseen months (%.2fR x %d, profit factor %.2f; needs > 0, >= %.2f and %d+ trades). No suggestions on %s.",
                    au.avgR(), au.trades(), au.profitFactor(), MIN_UNSEEN_PF, MIN_UNSEEN_TRADES, symbol);
        }
        return d;
    }

    /** The approval bar for one rule on one index, for the rule researcher: null when it passes, else the reason. */
    public static String rejection(Score sc, String symbol, double pfExtra) {
        var d = decide(List.of(sc), symbol, 1, pfExtra);
        return d.approvedId != null ? null : d.verdict;
    }

    /** Tests one rule on one underlying over the finder's history (the same split, charges and slippage as the finder). */
    public Score test(String key, Variant v, List<Ohlcv> bars) {
        var w = window(bars);
        if (w.cutoff() == null) throw new IllegalStateException("no candles");
        int lot = Math.max(1, strategy.lotOf(key));
        double costPoints = cfg.costPerLot / (0.5 * lot);
        boolean stock = !key.contains("_INDEX|");
        return evaluate(key, bars, v, cfg.squareOffMinute, stock ? cfg.slippagePct * 2 : cfg.slippagePct, costPoints, w.cutoff(), w.lastMonth());
    }

    private record Cached(LocalDate day, List<Ohlcv> bars) {}
    private final Map<String, Cached> barCache = new java.util.concurrent.ConcurrentHashMap<>();

    /** The finder's history window for an underlying, loaded once a day and kept for the rule researcher. */
    public List<Ohlcv> bars(String key) throws InterruptedException {
        LocalDate today = LocalDate.now(com.marketai.audit.Candles.IST);
        var c = barCache.get(key);
        if (c != null && c.day().equals(today)) return c.bars();
        LocalDate to = today.minusDays(1);
        var bars = loader.minutes(key, to.minusMonths(cfg.backtestMonths), to, msg -> { });
        barCache.put(key, new Cached(today, bars));
        return bars;
    }

    /** The index underlyings (the strategy.underlyings setting). */
    public List<String> indexKeys() {
        var out = new ArrayList<String>();
        for (String k : cfg.underlyings) if (k.contains("_INDEX|")) out.add(k);
        return out;
    }

    /** A rule the AI researcher proposed, tested, and then confirmed on paper. Looked up by the finder like an approved rule. */
    public record ConfirmedRule(String id, String label, String evidence) {}
    private volatile java.util.function.Function<String, ConfirmedRule> confirmedLookup = k -> null;
    public void setConfirmedLookup(java.util.function.Function<String, ConfirmedRule> f) { confirmedLookup = f == null ? k -> null : f; }

    private static final Map<String, Variant> DYNAMIC = new java.util.concurrent.ConcurrentHashMap<>();
    /** Makes a researcher rule findable by id (the agent and the audit look rules up by id). */
    public static void register(Variant v) { DYNAMIC.put(v.id(), v); }
    public static void unregister(String id) { DYNAMIC.remove(id); }

    /** Calls-only approval for an index (index-calls focus), or null. */
    public Variant approvedCalls(String key) {
        var o = outcomes.get(key);
        if (o != null && o.callsId() != null) return variant(o.callsId());
        var c = confirmedLookup.apply(key);
        return c == null ? null : variant(c.id());
    }

    /** Audit evidence for the index-calls focus: PASS only for an approved calls-only rule. */
    public Check evidenceCalls(String key) {
        var o = outcomes.get(key);
        var conf = o != null && o.callsId() != null ? null : confirmedLookup.apply(key);
        if (conf != null && variant(conf.id()) != null)
            return new Check("HISTORY", "setup-backtest", Status.PASS, "AI-researched rule, confirmed on paper: " + conf.label() + ". " + conf.evidence());
        if (o == null) return evidence(key);
        if (o.callsId() == null) return Check.block("HISTORY", "setup-backtest", "No calls-only rule passed the tests for " + o.symbol() + ". " + o.verdict());
        var t = o.callsTrain(); var u = o.callsUnseen();
        return new Check("HISTORY", "setup-backtest", Status.PASS, String.format(Locale.ROOT,
                "%s. Training %s to %s: %d trades, win rate %.0f%%, %.2fR per trade. Unseen %s to %s: %d trades, win rate %.0f%%, %.2fR per trade, profit factor %.2f.",
                o.callsLabel(), o.from(), o.cutoff(), t.trades(), t.winRatePct(), t.avgR(), o.cutoff(), o.to(), u.trades(), u.winRatePct(), u.avgR(), u.profitFactor()));
    }

    /** Audit evidence in Auto mode: PASS only for an approved variant. */
    public Check evidence(String key) {
        var o = outcomes.get(key);
        if (o == null)
            return Check.block("HISTORY", "setup-backtest", "The strategy finder has not tested " + strategy.symbolOf(key) + " yet (" + progress.message() + ")");
        if (o.approvedId() == null) return Check.block("HISTORY", "setup-backtest", o.verdict());
        var t = o.approvedTrain(); var u = o.approvedUnseen();
        return new Check("HISTORY", "setup-backtest", Status.PASS, String.format(Locale.ROOT,
                "%s. Training %s to %s: %d trades, win rate %.0f%%, %.2fR per trade. Unseen %s to %s: %d trades, win rate %.0f%%, %.2fR per trade, profit factor %.2f.",
                o.approvedLabel(), o.from(), o.cutoff(), t.trades(), t.winRatePct(), t.avgR(), o.cutoff(), o.to(), u.trades(), u.winRatePct(), u.avgR(), u.profitFactor()));
    }
}
