package com.marketai.ai;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import java.time.Duration;
import java.util.*;

@Service
public class AiResearchService {
    private final WebClient openai, ollama, claude;
    private final String key, openModel, localModel, claudeKey, claudeModel;
    private final String analysisProvider, researchProvider;
    private volatile boolean quotaExhausted;
    private static final String RULES = "Use only supplied facts. Explain uncertainty and missing data. Never approve, size or submit orders, invent prices or promise profits. Synthetic data is not live market data.";

    public AiResearchService(@Value("${openai.api-key:}") String key,
            @Value("${openai.model:gpt-4.1-mini}") String openModel,
            @Value("${ollama.base-url:http://localhost:11434}") String localUrl,
            @Value("${ollama.model:llama3.2}") String localModel,
            @Value("${ai.analysis-provider:AUTO}") String analysisProvider,
            @Value("${ai.research-provider:AUTO}") String researchProvider,
            @Value("${anthropic.api-key:}") String claudeKey,
            @Value("${anthropic.analysis-model:claude-sonnet-5-6}") String claudeModel) {
        this.key=key; this.openModel=openModel; this.localModel=localModel; this.claudeKey=claudeKey; this.claudeModel=claudeModel;
        this.analysisProvider=validate(analysisProvider,!claudeKey.isBlank(),"OLLAMA"); this.researchProvider=validate(researchProvider,!claudeKey.isBlank(),"OPENAI");
        claude=AiHttp.client("https://api.anthropic.com/v1");
        openai=AiHttp.client("https://api.openai.com/v1");
        ollama=WebClient.builder().baseUrl(localUrl).build();
    }
    /** AUTO = Claude when ANTHROPIC_API_KEY is set, otherwise the older default for that job. */
    static String validate(String provider,boolean claudeKeySet,String fallback) {
        String p=provider.trim().toUpperCase(Locale.ROOT);
        if(p.equals("AUTO")) return claudeKeySet?"CLAUDE":fallback;
        if(!Set.of("LOCAL","OLLAMA","OPENAI","CLAUDE").contains(p)) throw new IllegalArgumentException("AI provider must be LOCAL, CLAUDE, OPENAI, OLLAMA or AUTO");
        return p;
    }
    public String explain(String signal) {
        return call(analysisProvider,"Explain this trade signal and its risk in concise terms.",signal,Duration.ofSeconds(120));
    }
    public String research(String task,String data) {
        return call(researchProvider,task,data,Duration.ofSeconds(45));
    }
    public Map<String,Object> status() {
        return Map.of("analysisProvider",analysisProvider,"researchProvider",researchProvider,"ollamaModel",localModel,"openaiModel",openModel,"openaiKeyConfigured",!key.isBlank(),"openaiQuotaExhausted",quotaExhausted,"claudeModel",claudeModel,"claudeKeyConfigured",!claudeKey.isBlank());
    }
    private String call(String provider,String task,String data,Duration timeout) {
        if(provider.equals("LOCAL")) return "Local mode: use the Java trade rationale and audit; language-model research disabled.";
        try {
            if(provider.equals("OPENAI") && (key.isBlank()||quotaExhausted)) return "OpenAI unavailable: "+(quotaExhausted?"API credits exhausted; recharge and restart.":"API key missing.");
            if(provider.equals("CLAUDE")&&claudeKey.isBlank()) return "Claude unavailable: ANTHROPIC_API_KEY missing.";
            var messages=List.of(Map.of("role","system","content",RULES+" "+task),Map.of("role","user","content",data));
            Map<?,?> response;
            Object content;
            if(provider.equals("CLAUDE")) {
                final var claudeBody=ClaudeApi.body(claudeModel,RULES+" "+task,data,600,"low");
                response=AiHttp.withRetry(()->claude.post().uri("/messages").header("x-api-key",claudeKey).header("anthropic-version","2023-06-01")
                        .bodyValue(claudeBody).retrieve().bodyToMono(Map.class).block(timeout),1500);
                content=ClaudeApi.text(response); // the first part of an answer can be a thinking part
            } else if(provider.equals("OLLAMA")) {
                response=ollama.post().uri("/api/chat").bodyValue(Map.of("model",localModel,"stream",false,"messages",messages,"options",Map.of("temperature",0.1,"num_predict",250))).retrieve().bodyToMono(Map.class).block(timeout);
                content=((Map<?,?>)response.get("message")).get("content");
            } else {
                response=openai.post().uri("/chat/completions").headers(h->h.setBearerAuth(key)).bodyValue(Map.of("model",openModel,"messages",messages,"temperature",0.1,"max_completion_tokens",600)).retrieve().bodyToMono(Map.class).block(timeout);
                content=((Map<?,?>)((Map<?,?>)((List<?>)response.get("choices")).get(0)).get("message")).get("content");
            }
            if(!(content instanceof String text)||text.isBlank()) throw new IllegalStateException("Empty response");
            return "["+provider+"] "+text;
        } catch(WebClientResponseException e) {
            if(provider.equals("OPENAI")&&e.getStatusCode().value()==429&&(e.getResponseBodyAsString().contains("insufficient_quota")||e.getResponseBodyAsString().contains("credit_balance_exhausted"))) quotaExhausted=true;
            return provider+" unavailable: HTTP "+e.getStatusCode().value()+(quotaExhausted&&provider.equals("OPENAI")?" — credits exhausted; recharge and restart.":" — check provider configuration or limits.");
        } catch(Exception e) {
            e.printStackTrace();
            return provider+" unavailable: "+e.getClass().getSimpleName()+". Check service, model and connectivity. Use the Java trade rationale instead.";
        }
    }
}
