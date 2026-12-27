package com.marketai.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.marketai.upstox.UpstoxTokenService;
import com.marketai.upstox.PortfolioOrderStream;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.reactive.function.client.WebClient;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/** Read-only recovery: never adopts or liquidates account positions. */
@RestController
@RequestMapping("/api/v1/broker/recovery")
public class BrokerRecoveryController {
    private final WebClient client;
    private final UpstoxTokenService tokens;
    private final PortfolioOrderStream stream;
    public BrokerRecoveryController(WebClient upstoxWebClient, UpstoxTokenService tokens, PortfolioOrderStream stream) {
        this.client=upstoxWebClient; this.tokens=tokens; this.stream=stream;
    }
    private JsonNode read(String path, String token) {
        JsonNode result=client.get().uri(path).headers(h->h.setBearerAuth(token))
                .retrieve().bodyToMono(JsonNode.class).block(Duration.ofSeconds(15));
        if(result==null || !"success".equals(result.path("status").asText()) || !result.path("data").isArray())
            throw new IllegalStateException("Invalid broker response");
        return result.path("data");
    }
    @GetMapping
    public synchronized Map<String,Object> recover() {
        Map<String,Object> out=new LinkedHashMap<>();
        out.put("executionEnabled",false);
        out.put("checkedAt",Instant.now().toString());
        out.put("stream",stream.status());
        out.put("status","UNAVAILABLE");
        try {
            if(!"VALID".equals(tokens.cachedValidation())) return out;
            String token=tokens.requireToken();
            JsonNode positions=read("/v2/portfolio/short-term-positions",token);
            JsonNode orders=read("/v2/order/retrieve-all",token);
            if(!token.equals(tokens.requireToken())) return out;
            List<JsonNode> open=new ArrayList<>();
            for(JsonNode p:positions) {
                if(!p.path("quantity").isIntegralNumber()) throw new IllegalStateException("Unknown position quantity");
                if(p.path("quantity").asLong()!=0) open.add(p);
            }
            List<JsonNode> unresolved=new ArrayList<>();
            for(JsonNode o:orders) {
                String status=o.path("status").asText().trim().toLowerCase(Locale.ROOT);
                if(!Set.of("complete","cancelled","rejected").contains(status)) unresolved.add(o);
            }
            out.put("openPositions",open); out.put("unresolvedOrders",unresolved);
            out.put("status",open.isEmpty()&&unresolved.isEmpty()?"NO_OPEN_EXPOSURE_REPORTED":"REVIEW_REQUIRED");
            out.put("message","Read-only account snapshot; ownership and protective orders are not verified.");
        } catch(Exception e) {out.put("message","Recovery unavailable; no execution permitted.");}
        return out;
    }
}
