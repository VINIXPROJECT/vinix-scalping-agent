package com.marketai.chart;

import com.marketai.ai.AiTrader;
import com.marketai.audit.AuditData;
import com.marketai.autonomy.AgentRunner;
import com.marketai.market.MarketTickService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Live candle chart data for the underlyings the agent is watching, with what the AI is shown and what it last decided. */
@RestController
@RequestMapping("/api/v1/chart")
public class ChartController {
    private final AuditData data;
    private final MarketTickService ticks;
    private final AgentRunner runner;
    private final AiTrader ai;
    private final com.marketai.strategy.ShadowTracker shadow;

    public ChartController(AuditData data, MarketTickService ticks, AgentRunner runner, AiTrader ai, com.marketai.strategy.ShadowTracker shadow) {
        this.data = data; this.ticks = ticks; this.runner = runner; this.ai = ai; this.shadow = shadow;
    }

    @GetMapping("/underlyings")
    public Map<String, Object> underlyings() {
        var items = new ArrayList<String>(runner.watched().keySet());
        items.sort((a, b) -> Boolean.compare(isStock(a), isStock(b)) != 0 ? Boolean.compare(isStock(a), isStock(b)) : a.compareTo(b));
        var m = new LinkedHashMap<String, Object>();
        m.put("items", items);
        m.put("note", items.isEmpty() ? "Nothing is being watched yet. Start the agent (and log in to Upstox) and the underlyings appear here." : "");
        return m;
    }

    private static boolean isStock(String s) { return !(s.equals("NIFTY") || s.equals("BANKNIFTY") || s.equals("SENSEX") || s.equals("FINNIFTY") || s.equals("MIDCPNIFTY")); }

    @GetMapping
    public Map<String, Object> chart(@RequestParam(name = "symbol") String symbol) {
        String key = null, name = symbol;
        for (var e : runner.watched().entrySet()) if (e.getKey().equalsIgnoreCase(symbol)) { key = e.getValue(); name = e.getKey(); }
        if (key == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Not watched right now: " + symbol);
        var pack = data.get(key, true, 60);
        if (pack == null) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Candles are not loaded yet. Try again in a few seconds.");
        var t = ticks.fresh(key);
        var chart = ChartData.build(pack.minutes(), pack.daily(), Instant.now(), t == null ? Double.NaN : t.ltp().doubleValue());
        var m = new LinkedHashMap<String, Object>();
        m.put("symbol", name);
        m.put("chart", chart);
        m.put("decisions", chart == null ? List.of() : ai.decisionsFor(name, 8));
        // the paper trades on this underlying today (open and closed), so the chart shows what the AI and the rules actually did
        m.put("trades", chart == null ? List.of() : ChartData.markers(shadow.forUnderlyingOn(key, java.time.LocalDate.parse(chart.day()))));
        m.put("aiMode", ai.mode().name());
        m.put("at", Instant.now().toString());
        return m;
    }
}
