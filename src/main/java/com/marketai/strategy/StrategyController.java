package com.marketai.strategy;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

@RestController
@RequestMapping("/api/v1/strategy")
public class StrategyController {
    private final StrategyService service;
    private final ShadowTracker shadow;
    private final StrategyFinder finder;

    private final SkipTracker skips;
    @org.springframework.beans.factory.annotation.Autowired(required = false) private StrategyApproval approval;
    @org.springframework.beans.factory.annotation.Autowired(required = false) private OptionBacktest optionTest;
    @org.springframework.beans.factory.annotation.Autowired(required = false) private com.marketai.autonomy.AgentRunner agent;
    public StrategyController(StrategyService service, ShadowTracker shadow, StrategyFinder finder, SkipTracker skips) { this.service = service; this.shadow = shadow; this.finder = finder; this.skips = skips; }

    @org.springframework.beans.factory.annotation.Autowired(required=false) private com.marketai.ai.LocalLearning localLearning;
    @GetMapping("/local-ml") public Map<String,Object> localMl(){
        var m=new java.util.LinkedHashMap<String,Object>(localLearning==null?Map.of("status","Unavailable"):localLearning.status());
        if(agent!=null)try{m.putAll(agent.localHealth());}catch(RuntimeException ignored){}
        return m;
    }

    /** Settings, test runs and a summary of every finished history test. */
    @GetMapping
    public Map<String, Object> overview() {
        var c = service.config();
        var summaries = new ArrayList<Map<String, Object>>();
        service.results().forEach((k, r) -> summaries.add(Map.of("key", k, "symbol", service.symbolOf(k), "from", String.valueOf(r.from()), "to", String.valueOf(r.to()),
                "all", r.all(), "verdict", r.verdict(), "verdictReason", r.verdictReason())));
        var settings = new LinkedHashMap<String, Object>();
        settings.put("mode", service.mode());
        settings.put("focus", service.focus());
        settings.put("underlyings", c.underlyings);
        settings.put("setup", c.params);
        settings.put("delta", List.of(c.minDelta, c.maxDelta));
        settings.put("maxSpreadPct", c.maxSpreadPct);
        settings.put("avoidExpiryDay", c.avoidExpiryDay);
        settings.put("timeStopMinutes", c.timeStopMinutes);
        settings.put("backtestMonths", c.backtestMonths);
        settings.put("minTrades", c.minTrades);
        settings.put("scalp", c.scalp);
        settings.put("scalpDelta", List.of(c.scalpMinDelta, c.scalpMaxDelta));
        settings.put("scalpTimeStopMinutes", c.scalpTimeStopMinutes);
        settings.put("scalpMaxPerUnderlying", c.scalpMaxPerUnderlying);
        settings.put("scalpStockInstrument", c.scalpStockInstrument);
        return Map.of("settings", settings, "runs", service.runs(), "results", summaries, "mode", service.mode(), "focus", service.focus(), "modes", StrategyService.MODES);
    }

    /** Dashboard switch: choose the active strategy. Takes effect at the next scan (within 5 seconds). */
    @PostMapping("/mode")
    public Map<String, Object> mode(@RequestParam(name = "value") String value) {
        try { service.setMode(value); } catch (IllegalArgumentException e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage()); }
        return overview();
    }

    /** Dashboard switch: scan and suggest only the indices (NIFTY, BANKNIFTY, SENSEX calls) or only the stocks. */
    @PostMapping("/focus")
    public Map<String, Object> focus(@RequestParam(name = "value") String value) {
        try { service.setFocus(value); } catch (IllegalArgumentException e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage()); }
        return overview();
    }

    @GetMapping("/underlyings")
    public List<Map<String, Object>> underlyings() { return service.underlyings(); }

    /** Full result of the last history test for one underlying, including every simulated trade. */
    @GetMapping("/backtest")
    public SetupBacktester.Result result(@RequestParam(name = "underlying") String underlying) {
        var r = service.result(underlying);
        if (r == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No finished test for this underlying yet");
        return r;
    }

    /** Start a history test in the background. */
    @PostMapping("/backtest")
    public Map<String, Object> start(@RequestParam(name = "underlying") String underlying, @RequestParam(name = "months", defaultValue = "6") int months) {
        try { return Map.of("started", service.start(underlying, months), "runs", service.runs()); }
        catch (IllegalArgumentException e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage()); }
    }

    /** Strategy finder: progress, rules, and per-index outcome (approved variant, training vs unseen results). */
    @GetMapping("/finder")
    public Map<String, Object> finder() {
        var m = new LinkedHashMap<String, Object>();
        m.put("progress", finder.progress());
        m.put("variants", StrategyFinder.GRID.size());
        m.put("rules", Map.of("minTrainTrades", StrategyFinder.MIN_TRAIN_TRADES, "minTrainProfitFactor", StrategyFinder.MIN_TRAIN_PF,
                "minUnseenTrades", StrategyFinder.MIN_UNSEEN_TRADES, "minUnseenProfitFactor", StrategyFinder.MIN_UNSEEN_PF, "months", service.config().backtestMonths,
                "minLastMonthTrades", StrategyFinder.MIN_LAST_MONTH_TRADES));
        m.put("universe", finder.universe().stream().map(service::symbolOf).toList());
        m.put("outcomes", finder.outcomes());
        return m;
    }

    /** Start the strategy finder for every index (runs in the background, several minutes). */
    @PostMapping("/finder")
    public Map<String, Object> runFinder() { return Map.of("started", finder.start(), "progress", finder.progress()); }

    /** No-money forward test: how every recommendation would have turned out. */
    @GetMapping("/forward")
    public Map<String, Object> forward() { return shadow.stats(); }

    /** Which strategies may place real orders by themselves, and why not. */
    @GetMapping("/approval")
    public Map<String, Object> approval() {
        if (approval == null) return Map.of("required", true, "unavailable", true, "limits", Map.of(), "rows", List.of(), "waiting", List.of());
        return Map.of("required", approval.required(), "limits", approval.limits(), "rows", approval.status((agent == null ? com.marketai.ai.ScalpAi.VERSION : agent.scalpVersion())), "waiting", agent == null ? List.of() : agent.waitingSetups(),
                "optionTest", optionTest == null ? Map.of() : optionTest.status());
    }

    /** Stop, keep testing or wait for more trades, per strategy, and what stands out in its losses. */
    @GetMapping("/performance")
    public List<Map<String, Object>> performance() { return PerformanceReport.build(shadow.closedAll(), (agent == null ? com.marketai.ai.ScalpAi.VERSION : agent.scalpVersion())); }

    /** What stricter scalper settings would have made of the trades already taken. */
    @GetMapping("/what-if")
    public Map<String, Object> whatIf() { return WhatIf.build(shadow.closedAll(), (agent == null ? com.marketai.ai.ScalpAi.VERSION : agent.scalpVersion())); }

    /** Test the current rule of every index on past option prices now (it also runs by itself after the strategy finder). */
    @PostMapping("/option-test")
    public Map<String, Object> runOptionTest() { return optionTest == null ? Map.of("started", false) : Map.of("started", optionTest.start(true)); }

    /** The AI scalper's looks in a fixed shape, with what the index did after each skip (saved or missed). */
    @GetMapping("/skips")
    public Map<String, Object> skips() { return skips.summary(); }
}
