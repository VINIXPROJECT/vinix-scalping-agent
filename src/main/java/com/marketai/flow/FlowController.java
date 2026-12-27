package com.marketai.flow;

import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.*;

/** The order-flow page. Read only. */
@RestController
@RequestMapping("/api/v1/flow")
public class FlowController {
    private final FlowBoard board; private final FlowRecord record; private final DayPaths paths;
    public FlowController(FlowBoard board, FlowRecord record, DayPaths paths) { this.board = board; this.record = record; this.paths = paths; }

    @GetMapping
    public Map<String, Object> flow() {
        var m = new LinkedHashMap<String, Object>(); var s = board.snap();
        m.put("at", s == null ? null : s.at().toString());
        m.put("since", s == null || s.since() == null ? null : s.since().toString());
        m.put("live", s != null && s.at().plusSeconds(90).isAfter(Instant.now()));
        m.put("stocks", s == null ? 0 : s.stocks()); m.put("up", s == null ? 0 : s.up()); m.put("down", s == null ? 0 : s.down());
        m.put("indices", s == null ? List.of() : s.indices().stream().map(this::view).toList());
        m.put("buyers", s == null ? List.of() : s.buyers().stream().map(this::view).toList());
        m.put("sellers", s == null ? List.of() : s.sellers().stream().map(this::view).toList());
        m.put("ideas", s == null ? List.of() : s.ideas());
        m.put("all", board.stocks().stream().map(r -> { var x = new LinkedHashMap<String, Object>(); x.put("symbol", r.symbol()); x.put("price", r.price()); x.put("changePct", r.changePct()); x.put("side", r.flow().side()); x.put("agree", r.flow().agree()); x.put("n", r.flow().n()); x.put("strength", r.strength()); return x; }).toList());
        m.put("record", record.summary());
        return m;
    }

    /** The day so far, one line per share. */
    @GetMapping("/paths") public Map<String, Object> paths() { return paths.view(); }

    /** One share in detail. "candles" is empty while they are being fetched. */
    @GetMapping("/stock") public Map<String, Object> stock(@RequestParam("symbol") String symbol) {
        var r = board.open(symbol, Instant.now()); return r == null ? Map.of("unknown", true) : view(r);
    }

    private Map<String, Object> view(FlowBoard.Row r) {
        var m = new LinkedHashMap<String, Object>();
        m.put("symbol", r.symbol()); m.put("price", r.price()); m.put("changePct", r.changePct()); m.put("side", r.flow().side()); m.put("agree", r.flow().agree()); m.put("n", r.flow().n());
        m.put("signs", r.flow().signs()); m.put("strength", r.strength()); m.put("buyPct", r.buyPct()); m.put("vwapPct", r.vwapPct()); m.put("heavyUp", r.heavyUp()); m.put("oiChangePct", r.oiChangePct()); m.put("positions", r.positions()); m.put("seen", r.seen()); m.put("average", r.vwapPct() == null ? null : r.price() / (1 + r.vwapPct() / 100));
        var bars = board.bars(r.key()); int n = bars.size();
        m.put("candles", bars.stream().map(b -> new double[]{com.marketai.audit.Candles.minuteOfDay(b.time()), b.open(), b.high(), b.low(), b.close(), b.volume()}).toList());
        m.put("zones", r.zones().stream().filter(z -> z.distance(r.price()) <= r.price() * 0.015 && z.age() + 1 < n).limit(4).map(z -> { var x = new LinkedHashMap<String, Object>(); x.put("buy", z.buy()); x.put("low", z.low()); x.put("high", z.high()); x.put("from", com.marketai.audit.Candles.minuteOfDay(bars.get(n - 1 - z.age()).time())); x.put("quality", z.quality()); x.put("notes", z.notes()); x.put("tested", z.touched()); return x; }).toList());
        for (boolean buy : new boolean[]{true, false}) {
            var z = Zones.nearest(r.zones(), buy, r.price(), r.price() * 0.015); if (z == null) { m.put(buy ? "buyZone" : "sellZone", null); continue; }
            var v = new LinkedHashMap<String, Object>(); v.put("low", z.low()); v.put("high", z.high()); v.put("awayPct", z.distance(r.price()) / r.price() * 100); v.put("quality", z.quality()); v.put("notes", z.notes()); m.put(buy ? "buyZone" : "sellZone", v);
        }
        return m;
    }
}
