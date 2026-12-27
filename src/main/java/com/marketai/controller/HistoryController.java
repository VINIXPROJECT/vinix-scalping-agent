package com.marketai.controller;
import com.fasterxml.jackson.databind.JsonNode;
import com.marketai.upstox.UpstoxTokenService;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.reactive.function.client.WebClient;
import java.time.*;
@RestController
@RequestMapping("/api/v1/history")
public class HistoryController {
 private final WebClient client; private final UpstoxTokenService tokens;
 public HistoryController(WebClient upstoxWebClient,UpstoxTokenService tokens){this.client=upstoxWebClient;this.tokens=tokens;}
 @GetMapping public JsonNode candles(@RequestParam("instrument") String instrument,@RequestParam("from") LocalDate from,@RequestParam("to") LocalDate to){
 if(from.isAfter(to)||from.plusDays(30).isBefore(to)||to.isAfter(LocalDate.now(ZoneId.of("Asia/Kolkata"))))throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,"Choose a valid date range of up to 30 days");
 return client.get().uri(b->b.pathSegment("v3","historical-candle",instrument,"minutes","1",to.toString(),from.toString()).build()).headers(h->h.setBearerAuth(tokens.requireToken())).retrieve().bodyToMono(JsonNode.class).block(Duration.ofSeconds(20));
 }
}
