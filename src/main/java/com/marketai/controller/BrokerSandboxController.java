package com.marketai.controller;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.reactive.function.client.WebClient;
import java.time.Duration;
import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

/** Isolated payload validation. Never uses the live OAuth token or live order host. */
@RestController
@RequestMapping("/api/v1/broker/sandbox")
public class BrokerSandboxController {
    private final WebClient client = WebClient.builder().baseUrl("https://sandbox.upstox.com").build();
    private final String token;
    public BrokerSandboxController(@Value("${UPSTOX_SANDBOX_TOKEN:}") String token) { this.token=token; }
    public record Request(String instrument, int quantity, BigDecimal price, String side, String confirmation) {}
    @PostMapping("/order")
    public JsonNode place(@RequestBody Request r) {
        if(token.isBlank()) throw new ResponseStatusException(HttpStatus.CONFLICT,"Configure a separate sandbox token");
        if(!"SANDBOX ONLY".equals(r.confirmation()) || r.instrument()==null || !r.instrument().matches("NSE_FO\\|[0-9]+") || r.quantity()<1 || r.price()==null || r.price().signum()<=0 || !("BUY".equals(r.side())||"SELL".equals(r.side())))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Explicit sandbox confirmation, NSE_FO key, positive quantity and limit price required");
        var payload=Map.ofEntries(Map.entry("instrument_token",r.instrument()),Map.entry("quantity",r.quantity()),Map.entry("price",r.price()),Map.entry("transaction_type",r.side()),Map.entry("product","I"),Map.entry("validity","DAY"),Map.entry("order_type","LIMIT"),Map.entry("disclosed_quantity",0),Map.entry("trigger_price",0),Map.entry("is_amo",false),Map.entry("tag",UUID.randomUUID().toString().replace("-","").substring(0,20)));
        return client.post().uri("/v2/order/place").headers(h->h.setBearerAuth(token)).bodyValue(payload).retrieve().bodyToMono(JsonNode.class).block(Duration.ofSeconds(15));
    }
}
