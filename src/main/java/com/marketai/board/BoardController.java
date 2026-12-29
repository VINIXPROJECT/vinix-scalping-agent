package com.marketai.board;

import com.marketai.audit.Candles;
import com.marketai.broker.ExecutionLedger;
import com.marketai.controller.NseOptionsController;
import com.marketai.market.MarketTickService;
import com.marketai.notice.Notices;
import com.marketai.paper.PaperController;
import com.marketai.signal.*;
import com.marketai.strategy.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.*;
import java.util.*;

/** Read-only calls behind the Suggestions, By strategy, EMA and VWAP and notification screens, and the live line that tells open pages to refresh. */
@RestController
@RequestMapping("/api/v1/board")
public class BoardController {
    private final ShadowTracker shadow; private final PaperController paper; private final ExecutionLedger ledger; private final SkipTracker skips; private final SignalDesk desk; private final NseOptionsController nse;
    private final MarketTickService ticks; private final Notices notices; private final LabBacktest backtest; private final com.marketai.broker.ExecutionQualityMonitor quality; private final com.marketai.ai.LocalLearning learning; private final PaperLimits paperLimits; private final com.marketai.broker.RiskLimits realLimits; private volatile Map<String, NseOptionsController.Contract> contracts = Map.of(); private volatile Object catalogSeen;

    public BoardController(ShadowTracker shadow, PaperController paper, ExecutionLedger ledger, SkipTracker skips, SignalDesk desk, NseOptionsController nse, MarketTickService ticks, Notices notices, LabBacktest backtest, com.marketai.broker.ExecutionQualityMonitor quality, com.marketai.ai.LocalLearning learning, PaperLimits paperLimits, com.marketai.broker.RiskLimits realLimits) {
        this.paperLimits = paperLimits; this.realLimits = realLimits; this.quality = quality; this.learning = learning;
        this.shadow = shadow; this.paper = paper; this.ledger = ledger; this.skips = skips; this.desk = desk; this.nse = nse; this.ticks = ticks; this.notices = notices; this.backtest = backtest;
    }

    private Map<String, NseOptionsController.Contract> contracts() {
        try { var l = nse.catalog(); if (l != catalogSeen) { var m = new HashMap<String, NseOptionsController.Contract>(l.size() * 2); for (var c : l) m.put(c.key(), c); contracts = m; catalogSeen = l; } } catch (RuntimeException ignored) { }
        return contracts;
    }
    private List<Map<String, Object>> rows(LocalDate from) {
        var trades = paper.current().stream().filter(t -> t.created != null && !Candles.day(t.created).isBefore(from)).toList();
        Double free = paper.freeCapital(); var byKey = contracts();
        return SuggestionBoard.rows(new SuggestionBoard.Sources(shadow.since(from), trades, ledger::ordersFor, skips.since(from), desk.outcomes().stream().filter(o -> !Candles.day(o.at()).isBefore(from)).toList(), byKey::get,
                k -> { var q = ticks.fresh(k); return q == null ? null : new double[]{q.bid().doubleValue(), q.ask().doubleValue()}; }, free, quality.expected()));
    }

    @GetMapping("/suggestions") public Map<String, Object> suggestions(@RequestParam(name = "days", defaultValue = "1") int days) {
        var r = rows(Candles.day(Instant.now()).minusDays(Math.max(1, Math.min(31, days)) - 1L)); return Map.of("at", Instant.now().toString(), "total", r.size(), "rows", r.subList(0, Math.min(600, r.size())));
    }
    private static Set<String> values(List<Map<String, Object>> rows, String k) { var s = new TreeSet<String>(); rows.forEach(x -> { if (x.get(k) != null) s.add(String.valueOf(x.get(k))); }); return s; }
    @GetMapping("/performance") public Map<String, Object> performance(@RequestParam(name = "days", defaultValue = "31") int days, @RequestParam(name = "mode", defaultValue = "") String mode, @RequestParam(name = "symbol", defaultValue = "") String symbol,
            @RequestParam(name = "strategy", defaultValue = "") String strategy, @RequestParam(name = "version", defaultValue = "") String version, @RequestParam(name = "regime", defaultValue = "") String regime, @RequestParam(name = "day", defaultValue = "") String day) {
        var r = rows(Candles.day(Instant.now()).minusDays(Math.max(1, Math.min(366, days)) - 1L)); var want = Map.of("mode", mode, "symbol", symbol, "strategy", strategy, "version", version, "regime", regime, "day", day);
        var f = r.stream().filter(x -> want.entrySet().stream().allMatch(e -> e.getValue().isBlank() || e.getValue().equals(String.valueOf(x.get(e.getKey()))))).toList();
        return Map.of("limits", Map.of("paperCapital", paperLimits.capital(), "paperRisk", paperLimits.risk(), "realCapital", realLimits.capital(), "realRisk", realLimits.risk()), "at", Instant.now().toString(), "strategies", SuggestionBoard.performance(f), "trades", SuggestionBoard.trades(f, 300), "symbols", values(r, "symbol"), "names", values(r, "strategy"), "versions", values(r, "version"), "regimes", values(r, "regime"));
    }
    /** Is what the pages show still current? Prices, the signal check and, when real orders are on, the match with Upstox. */
    @GetMapping("/health") public Map<String, Object> health() {
        var now = Instant.now(); boolean open = Candles.isSession(now); var out = new LinkedHashMap<String, Object>(); var bad = new ArrayList<String>(); var prices = new ArrayList<Map<String, Object>>();
        for (String k : desk.keys()) { var t = ticks.latest(k); Long age = t == null ? null : Math.max(0, Duration.between(t.receivedTime(), now).toSeconds()); var m = new LinkedHashMap<String, Object>(); m.put("symbol", SignalDesk.symbol(k)); m.put("ageSeconds", age); prices.add(m); if (open && (age == null || age > 60)) bad.add(age == null ? SignalDesk.symbol(k) + ": no live price yet" : SignalDesk.symbol(k) + ": last price is " + (age < 120 ? age + " seconds" : age / 60 + " minutes") + " old"); }
        var at = desk.checkedAt(); if (open && at != null && at.plusSeconds(120).isBefore(now)) bad.add("The EMA and VWAP check has not run for " + Duration.between(at, now).toMinutes() + " minutes");
        var l = ledger.status(); boolean live = Boolean.TRUE.equals(l.get("liveSwitch")), matched = Boolean.TRUE.equals(l.get("reconciled")); if (live && !matched) bad.add("Orders are not matched with Upstox yet, so real quantities may be behind");
        out.put("at", now.toString()); out.put("marketOpen", open); out.put("prices", prices); out.put("signalsAt", at == null ? null : at.toString()); out.put("liveOrders", live); out.put("matchedWithUpstox", matched); out.put("problems", bad); return out;
    }
    @GetMapping("/signals") public Map<String, Object> signals() { var m = new LinkedHashMap<>(desk.view()); var test = backtest.status(); m.put("backtest", test);
        try {
            @SuppressWarnings("unchecked") var past = test.get("rows") instanceof List<?> l ? (List<Map<String, Object>>) l : List.<Map<String, Object>>of(); var closed = shadow.closedAll();
            m.put("gate", Map.of("rules", List.of(LabGate.rule("VWAP scalp", SignalDesk.VWAP, com.marketai.ai.AiTrader.LAB_VWAP, SignalDesk.VWAP_VERSION, closed, past), LabGate.rule("EMA crossover", SignalDesk.EMA, com.marketai.ai.AiTrader.LAB_EMA, SignalDesk.EMA_VERSION, closed, past), LabGate.rule("Golden / Death Cross", SignalDesk.CROSS, com.marketai.ai.AiTrader.LAB_CROSS, SignalDesk.CROSS_VERSION, closed, past)), "paired", LabGate.paired(closed, com.marketai.ai.LocalAgents.VERSION)));
        } catch (RuntimeException e) { m.put("gate", null); }
        try { m.put("crosses", CrossStats.view(shadow.closedAll())); } catch (RuntimeException e) { m.put("crosses", null); }
        m.put("learning", learning.status().get("strategies")); return m; }
    @PostMapping("/backtest") public Map<String, Object> run() { return backtest.start(); }
    @GetMapping("/notices") public Map<String, Object> notices() { return notices.view(300); }
    @PostMapping("/notices/read") public Map<String, Object> read() { notices.readAll(); return notices.view(300); }
    @GetMapping(value = "/live", produces = "text/event-stream") public SseEmitter live() { return notices.open(); }
}
