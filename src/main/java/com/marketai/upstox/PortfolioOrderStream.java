package com.marketai.upstox;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.reactive.function.client.WebClient;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;

/** Read-only order notifications; REST remains authoritative for reconciliation. */
@Service
public class PortfolioOrderStream {
 private final WebClient client; private final UpstoxTokenService tokens; private final ObjectMapper json;
 private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
 private volatile WebSocket socket; private volatile String note="Disconnected"; private volatile String lastUpdate="Never";
 private final Map<String,JsonNode> orders=new ConcurrentHashMap<>();
 public PortfolioOrderStream(WebClient upstoxWebClient,UpstoxTokenService tokens,ObjectMapper json){this.client=upstoxWebClient;this.tokens=tokens;this.json=json;}
 @Scheduled(scheduler="protection",fixedDelay=15000) public void maintain(){
  if(!"VALID".equals(tokens.cachedValidation())){var old=socket;socket=null;if(old!=null)old.abort();orders.clear();note="Authentication required";return;}
  if(socket!=null&&!socket.isInputClosed()&&!socket.isOutputClosed())return;
  try{var auth=client.get().uri("/v2/feed/portfolio-stream-feed/authorize").headers(h->h.setBearerAuth(tokens.requireToken())).retrieve().bodyToMono(JsonNode.class).block(Duration.ofSeconds(10));
   URI uri=URI.create(auth.path("data").path("authorized_redirect_uri").asText());if(!"wss".equals(uri.getScheme()))throw new IllegalStateException("Invalid stream URI");
   socket=http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(10)).buildAsync(uri,new WebSocket.Listener(){
    private final StringBuilder buffer=new StringBuilder();
    public void onOpen(WebSocket ws){note="Connected";ws.request(1);}
    public CompletionStage<?> onText(WebSocket ws,CharSequence data,boolean last){buffer.append(data);if(last){try{var event=json.readTree(buffer.toString());String id=event.path("order_id").asText();if(!id.isBlank()){orders.put(id,event);lastUpdate=Instant.now().toString();}}catch(Exception e){note="Message decode failed";}finally{buffer.setLength(0);}}ws.request(1);return null;}
    public CompletionStage<?> onClose(WebSocket ws,int code,String reason){note="Disconnected";return null;}
    public void onError(WebSocket ws,Throwable error){note="Stream error";ws.abort();}
   }).join();
  }catch(Exception e){note="Connection failed; retry scheduled";socket=null;}
 }
 public Map<String,Object> status(){return Map.of("connected",socket!=null&&!socket.isInputClosed()&&!socket.isOutputClosed(),"note",note,"lastUpdate",lastUpdate,"updates",orders.size());}
}
