package com.marketai.autonomy;

import com.fasterxml.jackson.databind.JsonNode;
import com.marketai.upstox.UpstoxTokenService;
import com.marketai.phase4.Journal;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import jakarta.annotation.PreDestroy;

/** Completed one-minute broker candles only. No synthetic or tick-sample fallback. */
@Service
public class CandleWarmup {
    private final WebClient client;
    private final UpstoxTokenService tokens;
    private final Journal journal;
    private final org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor worker = new org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor();
    private final Map<String,Series> cache = new ConcurrentHashMap<>();
    private final Set<String> pending = ConcurrentHashMap.newKeySet();
    private final Map<String,Instant> retry = new ConcurrentHashMap<>();
    public record Bar(Instant time,double close) {}
    public record Series(List<Bar> bars,Instant fetched) {}
    public CandleWarmup(WebClient upstoxWebClient,UpstoxTokenService tokens,Journal journal){this.client=upstoxWebClient;this.tokens=tokens;this.journal=journal;worker.setCorePoolSize(1);worker.setMaxPoolSize(1);worker.setQueueCapacity(100);worker.initialize();}
    public List<Double> closes(String key){
        Series s=cache.get(key); Instant now=Instant.now();
        if((s==null||s.fetched().plusSeconds(60).isBefore(now)) && !retry.getOrDefault(key,Instant.EPOCH).isAfter(now) && pending.add(key)){
            try{worker.execute(()->load(key));}catch(RejectedExecutionException e){pending.remove(key);}
        }
        // Do not qualify a signal on an old cached candle series during the session.
        if(s==null||s.bars().isEmpty()||s.fetched().plusSeconds(180).isBefore(now))return List.of();
        if(UniverseScanner.session() && s.bars().get(s.bars().size()-1).time().plusSeconds(180).isBefore(now))return List.of();
        return s.bars().stream().map(Bar::close).toList();
    }
    public Map<String,Object> progress(){Instant now=Instant.now();return Map.of("cached",cache.size(),"ready",cache.values().stream().filter(s->s.bars().size()>=21 && !s.fetched().plusSeconds(180).isBefore(now) && (!UniverseScanner.session() || !s.bars().get(s.bars().size()-1).time().plusSeconds(180).isBefore(now))).count(),"pending",pending.size(),"retrying",retry.values().stream().filter(t->t.isAfter(now)).count());}
    private void load(String key){
        try{
            if(!"VALID".equals(tokens.cachedValidation()))return;
            var bars=new TreeMap<Instant,Bar>();
            var old=cache.get(key);
            if(old==null)old=journal.load("candles:"+key,Series.class).orElse(null);
            if(old!=null)for(var b:old.bars())bars.put(b.time(),b);
            LocalDate today=LocalDate.now(ZoneId.of("Asia/Kolkata"));
            if(bars.size()<100 || bars.lastKey().isBefore(Instant.now().minus(Duration.ofDays(1)))){
                merge(bars,client.get().uri(b->b.pathSegment("v3","historical-candle",key,"minutes","1",today.toString(),today.minusDays(7).toString()).build()).headers(h->h.setBearerAuth(tokens.requireToken())).retrieve().bodyToMono(JsonNode.class).block(Duration.ofSeconds(15)));
            }
            merge(bars,client.get().uri(b->b.pathSegment("v3","historical-candle","intraday",key,"minutes","1").build()).headers(h->h.setBearerAuth(tokens.requireToken())).retrieve().bodyToMono(JsonNode.class).block(Duration.ofSeconds(15)));
            var result=new Series(bars.values().stream().skip(Math.max(0,bars.size()-100)).toList(),Instant.now());
            journal.save("candles:"+key,result);cache.put(key,result);
        }catch(Exception e){retry.put(key,Instant.now().plusSeconds(60));}
        finally{pending.remove(key);}
    }
    private void merge(TreeMap<Instant,Bar> bars,JsonNode response){
        if(response==null||!"success".equals(response.path("status").asText())||!response.path("data").path("candles").isArray())throw new IllegalStateException("Invalid candle response");
        Instant cutoff=Instant.now().minusSeconds(60);
        for(JsonNode row:response.path("data").path("candles")){
            if(!row.isArray()||row.size()<5)continue;
            Instant time=OffsetDateTime.parse(row.get(0).asText()).toInstant();double close=row.get(4).asDouble();
            if(!time.isAfter(cutoff)&&Double.isFinite(close)&&close>0)bars.put(time,new Bar(time,close));
        }
    }
    @PreDestroy public void shutdown(){worker.shutdown();}
}
