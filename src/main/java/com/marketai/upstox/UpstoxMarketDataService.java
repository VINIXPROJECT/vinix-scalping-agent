package com.marketai.upstox;

import com.fasterxml.jackson.databind.JsonNode;
import com.marketai.config.UpstoxProperties;
import com.marketai.domain.OptionContract;
import com.marketai.domain.OptionQuote;
import com.marketai.domain.Underlying;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

@Service
public class UpstoxMarketDataService {
    private final WebClient client;
    private final UpstoxProperties properties;
    private final UpstoxTokenService tokens;

    public UpstoxMarketDataService(WebClient upstoxWebClient, UpstoxProperties properties, UpstoxTokenService tokens) {
        this.client = upstoxWebClient;
        this.properties = properties; this.tokens = tokens;
    }

    private WebClient.RequestHeadersSpec<?> authorizedGet(String path, String instrumentKey, String expiry) {
        if (tokens.requireToken() == null || tokens.requireToken().isBlank()) {
            throw new IllegalStateException("UPSTOX_ACCESS_TOKEN is not configured");
        }
        return client.get().uri(uri -> uri.path(path)
                .queryParam("instrument_key", instrumentKey)
                .queryParamIfPresent("expiry_date",
                        java.util.Optional.ofNullable(expiry).filter(s -> !s.isBlank()))
                .build())
                .headers(h -> h.setBearerAuth(tokens.requireToken()));
    }

    public List<OptionContract> getContracts(Underlying underlying, String expiry) {
        JsonNode root = authorizedGet("/v2/option/contract", underlying.instrumentKey(), expiry)
                .retrieve().bodyToMono(JsonNode.class).block(java.time.Duration.ofSeconds(15));
        List<OptionContract> result = new ArrayList<>();
        if (root == null || !root.path("data").isArray()) return result;
        for (JsonNode n : root.path("data")) {
            result.add(new OptionContract(
                    text(n, "instrument_key"), text(n, "trading_symbol"),
                    text(n, "underlying_symbol"), text(n, "instrument_type"),
                    decimal(n, "strike_price"), LocalDate.parse(text(n, "expiry")),
                    decimal(n, "tick_size"), n.path("lot_size").asInt(),
                    n.path("freeze_quantity").asInt()));
        }
        return result;
    }

    public List<OptionQuote> getOptionChain(Underlying underlying, String expiry) {
        return getOptionChain(underlying.instrumentKey(), expiry);
    }

    public List<OptionQuote> getOptionChain(String underlyingKey, String expiry) {
        JsonNode root = authorizedGet("/v2/option/chain", underlyingKey, expiry)
                .retrieve().bodyToMono(JsonNode.class).block(java.time.Duration.ofSeconds(15));
        List<OptionQuote> result = new ArrayList<>();
        if (root == null || !root.path("data").isArray()) return result;
        for (JsonNode strike : root.path("data")) {
            BigDecimal strikePrice = decimal(strike, "strike_price");
            mapSide(result, strike.path("call_options"), "CE", strikePrice);
            mapSide(result, strike.path("put_options"), "PE", strikePrice);
        }
        return result;
    }

    private void mapSide(List<OptionQuote> out, JsonNode option, String type, BigDecimal strike) {
        if (option.isMissingNode() || option.isNull()) return;
        JsonNode m = option.path("market_data");
        JsonNode g = option.path("option_greeks");
        out.add(new OptionQuote(text(option, "instrument_key"), type, strike,
                decimal(m, "ltp"), decimal(m, "bid_price"), decimal(m, "ask_price"),
                m.path("bid_qty").asLong(), m.path("ask_qty").asLong(),
                m.path("volume").asLong(), m.path("oi").asLong(),
                decimal(g, "delta"), decimal(g, "iv"), decimal(g, "theta")));
    }

    private String text(JsonNode n, String field) {
        return n.path(field).asText("");
    }
    private BigDecimal decimal(JsonNode n, String field) {
        JsonNode v = n.path(field);
        return v.isNumber() ? v.decimalValue() : BigDecimal.ZERO;
    }
}
