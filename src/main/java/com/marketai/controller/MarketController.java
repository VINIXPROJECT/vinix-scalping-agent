package com.marketai.controller;

import com.marketai.domain.Underlying;
import com.marketai.market.MarketTickService;
import com.marketai.upstox.UpstoxMarketDataService;
import com.marketai.upstox.UpstoxWebSocketClient;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1")
public class MarketController {
    private final UpstoxMarketDataService data;
    private final UpstoxWebSocketClient websocket;
    private final MarketTickService ticks;

    public MarketController(UpstoxMarketDataService data,
            UpstoxWebSocketClient websocket, MarketTickService ticks) {
        this.data=data; this.websocket=websocket; this.ticks=ticks;
    }

    @GetMapping("/contracts")
    public Object contracts(@RequestParam(name="underlying") Underlying underlying,
                            @RequestParam(name="expiry", defaultValue="current_week") String expiry) {
        return data.getContracts(underlying, expiry);
    }

    @GetMapping("/option-chain")
    public Object chain(@RequestParam(name="underlying") Underlying underlying,
                        @RequestParam(name="expiry") String expiry) {
        return data.getOptionChain(underlying, expiry);
    }

    @PostMapping("/market-feed/subscribe")
    public Object subscribe(@RequestBody List<String> instrumentKeys) {
        websocket.connectAndSubscribe(instrumentKeys);
        return java.util.Map.of("requested", instrumentKeys.size(),
                "status", "CONNECTING", "note", "Check /market-feed/status before relying on data.");
    }

    @GetMapping("/market-feed/status")
    public Object feedStatus() {
        return java.util.Map.of("connected", websocket.isConnected(),
                "latestTicks", ticks.snapshot().size());
    }

    @GetMapping("/market-feed/latest")
    public Object latest() { return ticks.snapshot(); }

    @PostMapping("/market-feed/disconnect")
    public Object disconnect() {
        websocket.disconnect();
        return java.util.Map.of("status","DISCONNECTED");
    }
}
