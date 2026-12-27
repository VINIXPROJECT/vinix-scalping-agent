package com.marketai.controller;
import com.fasterxml.jackson.databind.JsonNode;
import com.marketai.upstox.UpstoxTokenService;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.reactive.function.client.WebClient;
import java.time.Duration;
@RestController
@RequestMapping("/api/v1/broker")
public class BrokerAccountController {
    private final com.marketai.upstox.PortfolioOrderStream stream; private final WebClient client; private final UpstoxTokenService tokens;
    public BrokerAccountController(WebClient upstoxWebClient,UpstoxTokenService tokens,com.marketai.upstox.PortfolioOrderStream stream){this.stream=stream;this.client=upstoxWebClient;this.tokens=tokens;}
    private Object get(String path){
        try { return client.get().uri(path).headers(h->h.setBearerAuth(tokens.requireToken())).retrieve().bodyToMono(JsonNode.class).block(Duration.ofSeconds(15)); }
        catch(org.springframework.web.reactive.function.client.WebClientResponseException e){
            int code=e.getStatusCode().value(); boolean maintenance=code==423 || e.getResponseBodyAsString().contains("UDAPI100072");
            return org.springframework.http.ResponseEntity.status(maintenance?423:code).body(java.util.Map.of("status","error","message",maintenance?"Upstox funds maintenance; retry later":"Upstox request failed (HTTP "+code+")","upstreamStatus",code));
        } catch(Exception e){return org.springframework.http.ResponseEntity.status(503).body(java.util.Map.of("status","error","message","Broker service unavailable; check authentication and connectivity"));}
    }
    @GetMapping("/stream") public Object stream(){return stream.status();}
    @GetMapping("/funds") public Object funds(){return get("/v2/user/get-funds-and-margin");}
    @GetMapping("/positions") public Object positions(){return get("/v2/portfolio/short-term-positions");}
    @GetMapping("/orders") public Object orders(){return get("/v2/order/retrieve-all");}
}
