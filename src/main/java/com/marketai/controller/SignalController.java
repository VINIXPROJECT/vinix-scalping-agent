package com.marketai.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.ai.AiResearchService;
import com.marketai.domain.OptionQuote;
import com.marketai.domain.Underlying;
import com.marketai.market.CandleAggregator;
import com.marketai.strategy.IndicatorService;
import com.marketai.strategy.SignalEngine;
import com.marketai.upstox.UpstoxMarketDataService;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/signals")
public class SignalController {
    private final UpstoxMarketDataService marketData;
    private final CandleAggregator candles;
    private final IndicatorService indicators;
    private final SignalEngine engine;
    private final AiResearchService ai;
    private final ObjectMapper mapper;

    public SignalController(UpstoxMarketDataService marketData,
            CandleAggregator candles, IndicatorService indicators,
            SignalEngine engine, AiResearchService ai, ObjectMapper mapper) {
        this.marketData=marketData;
        this.candles=candles;
        this.indicators=indicators;
        this.engine=engine;
        this.ai=ai;
        this.mapper=mapper;
    }

    @GetMapping("/evaluate")
    public Object evaluate(@RequestParam(name="underlying") Underlying underlying,
            @RequestParam(name="expiry") String expiry,
            @RequestParam(name="optionInstrumentKey") String optionInstrumentKey) throws Exception {

        var indexCandles = candles.candles(underlying.instrumentKey());
        var indexIndicators = indicators.calculate(indexCandles);
        if (indexIndicators == null) {
            return Map.of("status", "NO_TRADE",
                    "reason", "Not enough completed index candles. Subscribe to the underlying feed and wait for sufficient history.");
        }

        OptionQuote selected = marketData.getOptionChain(underlying, expiry)
                .stream()
                .filter(q -> q.instrumentKey().equals(optionInstrumentKey))
                .findFirst().orElse(null);

        if (selected == null) {
            return Map.of("status", "NO_TRADE",
                    "reason", "Option instrument key was not found in the requested option chain.");
        }

        var signal = engine.evaluate(underlying.symbol(), selected, indexIndicators);
        String signalJson = mapper.writeValueAsString(signal);
        String explanation = ai.explain(signalJson);

        return Map.of("signal", signal, "underlyingIndicators", indexIndicators,
                "aiExplanation", explanation,
                "executionEnabled", false,
                "note", "Research signal only. This endpoint cannot place orders.");
    }
}
