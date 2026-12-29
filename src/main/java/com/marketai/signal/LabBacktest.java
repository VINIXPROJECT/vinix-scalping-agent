
package com.marketai.signal;

import com.marketai.audit.*;
import com.marketai.controller.NseOptionsController;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.*;
import java.util.*;

/**
 * Replays the price part of the VWAP and EMA rules on past candles.
 * Entry is at the next candle's open.
 * Stop is evaluated before target when both are touched.
 *
 * Historical order flow, zones and option prices are not available,
 * so results are underlying-price proxies for research purposes.
 */
@Service
public class LabBacktest {

    public record Trade(
            Instant at,
            String rule,
            boolean put,
            String outcome,
            double r
    ) {}

    static final double COST_PCT = 0.02;

    static final int FROM = 9 * 60 + 45;
    static final int TO = 15 * 60;

    private final com.marketai.strategy.HistoryLoader loader;
    private final NseOptionsController nse;
    private final List<String> keys;

    private volatile Map<String, Object> last =
            Map.of("state", "IDLE");

    private volatile boolean running;

    public LabBacktest(
            com.marketai.strategy.HistoryLoader loader,
            NseOptionsController nse,
            @Value("${strategy.underlyings:NSE_INDEX|Nifty 50,NSE_INDEX|Nifty Bank,BSE_INDEX|SENSEX}")
            String underlyings
    ) {
        this.loader = loader;
        this.nse = nse;

        this.keys = Arrays.stream(underlyings.split(","))
                .map(String::trim)
                .filter(k -> k.contains("_INDEX|"))
                .toList();
    }

    public Map<String, Object> status() {
        return last;
    }

    public synchronized Map<String, Object> start() {

        if (running) {
            return last;
        }

        running = true;

        last = Map.of(
                "state", "RUNNING",
                "note", "Loading candles"
        );

        var t = new Thread(this::run, "lab-backtest");

        t.setDaemon(true);
        t.start();

        return last;
    }

    private void run() {

        try {

            var rows = new ArrayList<Map<String, Object>>();

            var day = Candles.day(Instant.now());
            var futures = nse.futures();

            for (String k : keys) {

                String f = futures.get(k);

                var spot = loader.minutes(
                        k,
                        day.minusDays(60),
                        day.minusDays(1),
                        n -> last = Map.of(
                                "state", "RUNNING",
                                "note", SignalDesk.symbol(k) + ": " + n
                        )
                );

                var bars = f == null
                        ? List.<Ohlcv>of()
                        : loader.minutes(
                        f,
                        day.minusDays(60),
                        day.minusDays(1),
                        n -> last = Map.of(
                                "state", "RUNNING",
                                "note", SignalDesk.symbol(k) + ": " + n
                        )
                );

                for (String rule : List.of(
                        SignalDesk.VWAP,
                        SignalDesk.EMA,
                        "EMA_ONLY",
                        SignalDesk.CROSS
                )) {

                    var m = new LinkedHashMap<String, Object>();

                    m.put("symbol", SignalDesk.symbol(k));
                    m.put("rule", rule);

                    var source = rule.equals(SignalDesk.VWAP)
                            ? bars
                            : spot;

                    var trades = replay(source, rule, bars);
                    m.putAll(summary(trades, source));

                    m.put(
                            "contract",
                            withoutVwap(rule)
                                    ? "Spot index"
                                    : f
                    );

                    m.put("dataMode", "UNDERLYING_PROXY");
                    m.put("rolloverVerified", false);

                    rows.add(m);

                    if (rule.equals(SignalDesk.CROSS)) { // each direction on its own as well
                        for (boolean down : new boolean[]{false, true}) {
                            var side = new LinkedHashMap<String, Object>(m);
                            side.putAll(summary(trades.stream().filter(t -> t.put() == down).toList(), source));
                            side.put("rule", down ? "CROSS_DOWN" : "CROSS_UP");
                            rows.add(side);
                        }
                    }
                }
            }

            last = Map.of(
                    "state", "DONE",
                    "at", Instant.now().toString(),
                    "rows", rows,
                    "costPct", COST_PCT
            );

        } catch (Exception e) {

            last = Map.of(
                    "state", "FAILED",
                    "note", String.valueOf(e.getMessage())
            );

        } finally {
            running = false;
        }
    }

    /** These rules look at the index only. */
    private static boolean withoutVwap(String rule) { return rule.equals("EMA_ONLY") || rule.equals(SignalDesk.CROSS); }

    /**
     * Pure replay using one-minute candles.
     */
    static List<Trade> replay(
            List<Ohlcv> bars,
            String rule
    ) {
        return replay(bars, rule, bars);
    }

    static List<Trade> replay(
            List<Ohlcv> bars,
            String rule,
            List<Ohlcv> futures
    ) {

        var futureDays =
                new HashMap<LocalDate, List<Ohlcv>>();

        for (var b : futures) {

            futureDays.computeIfAbsent(
                    Candles.day(b.time()),
                    d -> new ArrayList<>()
            ).add(b);
        }

        var out = new ArrayList<Trade>();
        var traded = new HashSet<String>();

        var days = new TreeMap<LocalDate, List<Integer>>();

        for (int i = 0; i < bars.size(); i++) {

            days.computeIfAbsent(
                    Candles.day(bars.get(i).time()),
                    d -> new ArrayList<>()
            ).add(i);
        }

        for (var e : days.entrySet()) {

            int first = e.getValue().get(0);

            int end = e.getValue().get(
                    e.getValue().size() - 1
            );

            int free = first;
            int calls = 0;

            for (int i = first + 20; i < end; i++) {

                if (MarketDataQualityGuard.problem(
                        bars.subList(first, i + 1),
                        rule.equals(SignalDesk.VWAP)
                ) != null) {
                    continue;
                }

                int minute = Candles.minuteOfDay(
                        bars.get(i).time()
                );

                if (i < free
                        || minute < FROM
                        || minute >= TO
                        || calls >= 6) {
                    continue;
                }

                double range = Candles.averageRange(
                        bars.subList(
                                Math.max(first, i - 13),
                                i + 1
                        ),
                        14
                );

                if (!(range > 0)) {
                    continue;
                }

                boolean five =
                        (minute - Candles.OPEN_MIN + 1) % 5 == 0;

                if (!rule.equals(SignalDesk.VWAP) && !five) {
                    continue;
                }

                var signalAt = bars.get(i).time();

                var fb = futureDays
                        .getOrDefault(e.getKey(), List.of())
                        .stream()
                        .filter(b -> !b.time().isAfter(signalAt))
                        .toList();

                /*
                 * Java 17 compatible.
                 *
                 * List.getLast() requires Java 21.
                 * Explicit empty-list validation prevents
                 * IndexOutOfBoundsException.
                 */
                var v = !fb.isEmpty()
                        && MarketDataQualityGuard.problem(
                        fb, true
                ) == null
                        && fb.get(fb.size() - 1)
                        .time()
                        .equals(bars.get(i).time())

                        ? VwapRead.read(
                        fb,
                        Candles.averageRange(fb, 14)
                )
                        : null;

                if (!withoutVwap(rule)
                        && (v == null
                        || v.choppy()
                        || v.side() == 0)) {
                    continue;
                }

                boolean put;
                String cross = null;
                double reward = SignalDesk.REWARD;
                int hold = SignalDesk.MINUTES;
                double risk;

                var now = bars.get(i)
                        .time()
                        .plusSeconds(60);

                if (rule.equals(SignalDesk.VWAP)) {

                    if (v.kind() == VwapRead.Kind.NONE) {
                        continue;
                    }

                    put = v.side() < 0;

                    risk = Math.max(
                            0.8 * range,
                            Math.abs(v.price() - v.stop())
                    );

                } else if (rule.equals(SignalDesk.CROSS)) {
                    /* the same rule as live; the option price, order flow and regime reading are not in past candles */
                    double close = bars.get(i).close();
                    var c = CrossRule.read(Candles.aggregate(bars.subList(Math.max(0, i - 2600), i + 1), 5, now), close, null, now);
                    if (c == null || c.state() != CrossRule.State.READY || traded.contains(c.id())) {
                        continue;
                    }
                    put = c.put();
                    risk = Math.abs(close - c.stop());
                    reward = CrossRule.REWARD;
                    hold = CrossRule.MINUTES;
                    cross = c.id();
                } else {

                    var s = EmaCross.read(
                            Candles.aggregate(
                                    bars.subList(
                                            Math.max(0, i - 1100),
                                            i + 1
                                    ),
                                    5,
                                    now
                            )
                    );

                    if (s == null) {
                        continue;
                    }

                    var c = s.fresh(13, 26, 0);

                    if (c == null) {

                        var q = s.fresh(5, 13, 0);

                        if (q != null
                                && Boolean.valueOf(q.up())
                                .equals(s.isAbove(13, 26))) {

                            c = q;
                        }
                    }

                    if (c == null
                            || (!withoutVwap(rule)
                            && (c.up() ? 1 : -1) != v.side())) {

                        continue;
                    }

                    put = !c.up();
                    risk = 1.6 * range;
                }

                if (cross == null && risk > 2.8 * range) {
                    continue;
                }

                if (!bars.get(i + 1)
                        .time()
                        .equals(
                                bars.get(i)
                                        .time()
                                        .plusSeconds(60)
                        )) {

                    continue;
                }

                double in = bars.get(i + 1).open();

                if (!Double.isFinite(risk)
                        || risk <= 0
                        || in * COST_PCT / 100 / risk > 0.5) {

                    continue;
                }

                /*
                 * Reject incomplete execution windows
                 * rather than fabricate fills.
                 */
                int horizon = Math.min(
                        end,
                        i + hold
                );

                boolean complete = true;

                for (int q = i + 1; q <= horizon; q++) {

                    if (!bars.get(q)
                            .time()
                            .equals(
                                    bars.get(q - 1)
                                            .time()
                                            .plusSeconds(60)
                            )) {

                        complete = false;
                    }
                }

                if (!complete) {
                    continue;
                }

                int s = put ? -1 : 1;

                double stop = in - s * risk;

                double target =
                        in + s * reward * risk;

                double exit = Double.NaN;

                String how = "Time";

                int j = i + 1;

                for (; j <= Math.min(
                        end,
                        i + hold
                ); j++) {

                    var b = bars.get(j);

                    boolean hitStop = put
                            ? b.high() >= stop
                            : b.low() <= stop;

                    boolean hitTarget = put
                            ? b.low() <= target
                            : b.high() >= target;

                    /*
                     * Conservative execution:
                     * stop takes priority over target.
                     */
                    if (hitStop) {

                        exit = j > i + 1
                                && s * (b.open() - stop) < 0
                                ? b.open()
                                : stop;

                        how = "Stop";
                        break;
                    }

                    if (hitTarget) {

                        exit = target;
                        how = "Target";
                        break;
                    }

                    exit = b.close();
                }

                double netR =
                        s * (exit - in) / risk
                                - in * COST_PCT / 100 / risk;

                out.add(
                        new Trade(
                                bars.get(i + 1).time(),
                                rule,
                                put,
                                how,
                                netR
                        )
                );

                if (cross != null) {
                    traded.add(cross);
                }
                calls++;
                free = j + 1;
            }
        }

        return out;
    }

    static Map<String, Object> summary(
            List<Trade> t,
            List<Ohlcv> bars
    ) {

        var m = new LinkedHashMap<String, Object>();

        double win = 0;
        double loss = 0;

        for (var x : t) {

            if (x.r() > 0) {
                win += x.r();
            } else {
                loss -= x.r();
            }
        }

        m.put(
                "days",
                bars.stream()
                        .map(b -> Candles.day(b.time()))
                        .distinct()
                        .count()
        );

        m.put("trades", t.size());

        m.put(
                "won",
                t.stream()
                        .filter(x -> x.r() > 0)
                        .count()
        );

        m.put(
                "averageR",
                t.isEmpty()
                        ? null
                        : (win - loss) / t.size()
        );

        m.put(
                "profitFactor",
                loss > 0
                        ? win / loss
                        : null
        );

        var dates = bars.stream()
                .map(b -> Candles.day(b.time()))
                .distinct()
                .sorted()
                .toList();

        var cutoff = dates.isEmpty()
                ? LocalDate.MAX
                : dates.get((int) (dates.size() * 0.6));

        var later = t.stream()
                .filter(x ->
                        !Candles.day(x.at()).isBefore(cutoff)
                )
                .toList();

        double equity = 0;
        double peak = 0;
        double dd = 0;

        for (var x : t) {

            equity += x.r();

            peak = Math.max(peak, equity);

            dd = Math.max(dd, peak - equity);
        }

        m.put("drawdownR", dd);
        m.put("laterTrades", later.size());
        m.put("splitDate", cutoff.toString());

        m.put(
                "laterR",
                later.isEmpty()
                        ? null
                        : later.stream()
                        .mapToDouble(Trade::r)
                        .average()
                        .orElse(0)
        );

        m.put(
                "verdict",
                t.size() < 30
                        ? "TOO_FEW"
                        : win > loss
                        ? "POSITIVE"
                        : "NEGATIVE"
        );

        return m;
    }
}
