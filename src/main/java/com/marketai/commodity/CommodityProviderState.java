package com.marketai.commodity;

import com.marketai.phase4.Journal;
import com.marketai.ai.ProviderBudget;
import com.fasterxml.jackson.databind.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import java.time.*;
import java.util.*;

/** Independent commodity provider. Credentials never enter snapshots, journals or HTTP responses. */
@Service
public class CommodityProviderState {
    public enum Mode { OWN, CLAUDE, HYBRID }
    public record Selection(Mode mode,long generation) {}
    private final Journal journal; private final ProviderBudget budget; private final ObjectMapper json; private final String key,model; private final WebClient http;
    private volatile Selection selection; private volatile String problem,apiError;
    public CommodityProviderState(Journal journal,ProviderBudget budget,ObjectMapper json,@Value("${anthropic.api-key:}") String key,@Value("${anthropic.fast-model:claude-sonnet-5-6}") String model,@Value("${ai.commodity.provider:LOCAL}") String initial){
        this.journal=journal;this.budget=budget;this.json=json;this.key=key==null?"":key.trim();this.model=model;
        http=WebClient.builder().baseUrl("https://api.anthropic.com/v1").build();
        selection=new Selection(migrate(parse(initial)),0);try{selection=journal.load("commodity-provider-v1",Selection.class).orElse(selection);if(selection.mode()==Mode.HYBRID){selection=new Selection(Mode.OWN,selection.generation()+1);journal.save("commodity-provider-v1",selection);}}catch(RuntimeException e){problem="Cannot restore commodity provider; entries blocked";}
    }
    private static Mode migrate(Mode m){return m==Mode.HYBRID?Mode.OWN:m;}
    static Mode parse(String mode){return Mode.valueOf("LOCAL".equalsIgnoreCase(mode)?"OWN":mode.trim().toUpperCase(Locale.ROOT));}
    public Selection selection(){return selection;}
    public boolean current(Selection s){return problem==null&&selection.equals(s);}
    public synchronized Selection set(String value){if(value==null||value.isBlank())throw new IllegalArgumentException("Choose OWN or CLAUDE");var m=parse(value);if(m==Mode.HYBRID)throw new IllegalArgumentException("Paid research disabled: choose OWN or CLAUDE");if(m!=Mode.OWN&&key.isEmpty())throw new IllegalStateException("Set ANTHROPIC_API_KEY first");if(m==selection.mode()&&problem==null)return selection;var n=new Selection(m,selection.generation()+1);journal.save("commodity-provider-v1",n);selection=n;problem=null;return n;}
    public String model(){return model;}
    public Map<String,Object> view(){var s=selection;var m=new LinkedHashMap<String,Object>();m.put("brain",s.mode());m.put("generation",s.generation());m.put("model",s.mode()==Mode.OWN?"Local Java":model);m.put("claudeReady",!key.isEmpty());m.put("problem",problem);m.put("apiError",apiError);m.put("usage",budget.view());return m;}
    /** Single HTTP attempt; no fallback or hidden retries. */
    JsonNode ask(Selection s,String prompt,Object context,Instant deadline,String opportunity){
        if(!current(s)||s.mode()!=Mode.CLAUDE)return null;if(key.isEmpty()){apiError="Missing ANTHROPIC_API_KEY; no fallback";return null;}ProviderBudget.Ticket ticket=null;long in=-1,out=-1,start=System.nanoTime();boolean ok=false;
        try{long ms=Duration.between(Instant.now(),deadline).toMillis();if(ms<=0)return null;ticket=budget.reserve("commodity",opportunity,model);
            var body=Map.of("model",model,"max_tokens",1800,"system",prompt,"messages",List.of(Map.of("role","user","content",json.writeValueAsString(context))));
            var resp=http.post().uri("/messages").header("x-api-key",key).header("anthropic-version","2023-06-01").bodyValue(body).retrieve().bodyToMono(JsonNode.class).block(Duration.ofMillis(Math.max(1,Math.min(ms,45000))));
            if(resp==null)throw new IllegalStateException("Empty response");in=resp.path("usage").path("input_tokens").asLong(-1);out=resp.path("usage").path("output_tokens").asLong(-1);
            if(!current(s)||!Instant.now().isBefore(deadline))throw new IllegalStateException("Expired or superseded response");
            if(!"end_turn".equals(resp.path("stop_reason").asText()))throw new IllegalStateException("Incomplete Claude response");
            var text=new StringBuilder();for(var part:resp.path("content"))if("text".equals(part.path("type").asText()))text.append(part.path("text").asText());
            var answer=json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(text.toString());if(!answer.isObject())throw new IllegalStateException("Expected JSON object");ok=true;apiError=null;return answer;
        }catch(Exception e){apiError=e.getClass().getSimpleName()+": "+(e instanceof org.springframework.web.reactive.function.client.WebClientResponseException w?"HTTP "+w.getStatusCode().value():"request unavailable, expired or malformed");return null;}
        finally{if(ticket!=null)try{budget.finish(ticket,ok,in,out,(System.nanoTime()-start)/1000000);}catch(RuntimeException e){apiError="API usage persistence failed";}}
    }
}
