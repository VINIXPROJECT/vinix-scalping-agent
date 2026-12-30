package com.marketai.upstox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.config.UpstoxProperties;
import com.marketai.domain.MarketTick;
import com.marketai.market.MarketTickHandler;
import com.upstox.marketdatafeederv3udapi.rpc.proto.MarketDataFeedV3.FeedResponse;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
public class UpstoxWebSocketClient {
    private final WebClient http;
    private final UpstoxProperties properties;
    private final UpstoxTokenService tokens;
    private final MarketTickHandler handler;
    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicBoolean connected = new AtomicBoolean(false);
    private volatile WebSocketClient socket;
    private WebSocketClient leaving; // the last line this feed gave up; Upstox counts it until it is really closed
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(UpstoxWebSocketClient.class);

    public UpstoxWebSocketClient(WebClient upstoxWebClient,
            UpstoxProperties properties, MarketTickHandler handler, UpstoxTokenService tokens) {
        this.http=upstoxWebClient; this.properties=properties; this.tokens=tokens; this.handler=handler;
    }

    /** The one place where the state changes: everybody who keeps running totals hears about it at once. */
    private void line(boolean up,String why) { if(connected.getAndSet(up)!=up) try{handler.onLine(up,why);}catch(RuntimeException ignored){} }

    public synchronized void connectAndSubscribe(List<String> instrumentKeys) {
        if (tokens.requireToken()==null || tokens.requireToken().isBlank())
            throw new IllegalStateException("UPSTOX_ACCESS_TOKEN is not configured");
        if (instrumentKeys==null || instrumentKeys.isEmpty())
            throw new IllegalArgumentException("At least one instrument key is required");

        JsonNode auth = http.get().uri("/v3/feed/market-data-feed/authorize")
                .headers(h -> h.setBearerAuth(tokens.requireToken()))
                .header("Accept", "*/*")
                .retrieve().bodyToMono(JsonNode.class).block(java.time.Duration.ofSeconds(15));
        String url = auth.path("data").path("authorized_redirect_uri").asText();
        if (url.isBlank()) throw new IllegalStateException("Upstox did not return authorized_redirect_uri");

        letOldLineGo();
        if (socket != null) { socket.close(); throw new IllegalStateException("Disconnect existing feed first"); }
        socket = new WebSocketClient(URI.create(url)) {
            @Override public void onOpen(ServerHandshake handshake) {
                if(socket!=this)return;
                try {
                    String request = mapper.writeValueAsString(Map.of(
                            "guid", java.util.UUID.randomUUID().toString(),
                            "method", "sub",
                            "data", Map.of("mode", properties.websocketMode(),
                                    "instrumentKeys", instrumentKeys)));
                    // Upstox V3 expects the subscription request as a binary WebSocket frame.
                    send(ByteBuffer.wrap(request.getBytes(StandardCharsets.UTF_8)));
                    if(socket==this)line(true,null);
                } catch (Exception e) { onError(e); }
            }
            @Override public void onMessage(ByteBuffer bytes) {
                if(socket!=this)return;
                try {
                    if(socket!=this)return; byte[] payload = new byte[bytes.remaining()];
                    bytes.get(payload);
                    FeedResponse response = FeedResponse.parseFrom(payload);
                    response.getFeedsMap().forEach((key, feed) -> {
                        var ltpc = feed.hasLtpc() ? feed.getLtpc()
                                : feed.hasFullFeed() && feed.getFullFeed().hasMarketFF()
                                    ? feed.getFullFeed().getMarketFF().getLtpc()
                                    : feed.hasFullFeed() && feed.getFullFeed().hasIndexFF() ? feed.getFullFeed().getIndexFF().getLtpc()
                                    : feed.hasFirstLevelWithGreeks()
                                        ? feed.getFirstLevelWithGreeks().getLtpc() : null;
                        if (ltpc == null || ltpc.getLtp() <= 0) return;
                        Instant now=Instant.now(); // one time for everything that came together
                        long volume=0; double bid=0, ask=0; long bidQ=0, askQ=0; double oi=0, delta=0, iv=0;
                        if (feed.hasFullFeed() && feed.getFullFeed().hasMarketFF()) {
                            var ff=feed.getFullFeed().getMarketFF();
                            volume=ff.getVtt(); oi=ff.getOi(); iv=ff.getIv();
                            handler.onBook(key,ff.getAtp(),ff.getTbq(),ff.getTsq(),ltpc.getCp());
                            if (ff.hasOptionGreeks()) { var gr=ff.getOptionGreeks(); delta=gr.getDelta(); handler.onGreeks(key,gr.getTheta(),gr.getGamma(),gr.getVega()); }
                            if (ff.hasMarketLevel() && ff.getMarketLevel().getBidAskQuoteCount()>0) {
                                var q=ff.getMarketLevel().getBidAskQuote(0);
                                bid=q.getBidP(); ask=q.getAskP(); bidQ=q.getBidQ(); askQ=q.getAskQ();
                                var bids=new java.util.ArrayList<com.marketai.market.Ladder.Level>();var asks=new java.util.ArrayList<com.marketai.market.Ladder.Level>();
                                for(int i=0;i<ff.getMarketLevel().getBidAskQuoteCount();i++){var x=ff.getMarketLevel().getBidAskQuote(i);bids.add(new com.marketai.market.Ladder.Level(x.getBidP(),x.getBidQ()));asks.add(new com.marketai.market.Ladder.Level(x.getAskP(),x.getAskQ()));}
                                handler.onLadder(key,new com.marketai.market.Ladder(bids,asks,now));
                            }
                        } else if (feed.hasFirstLevelWithGreeks()) {
                            var ff=feed.getFirstLevelWithGreeks();
                            volume=ff.getVtt(); oi=ff.getOi(); iv=ff.getIv();
                            if (ff.hasOptionGreeks()) { var gr=ff.getOptionGreeks(); delta=gr.getDelta(); handler.onGreeks(key,gr.getTheta(),gr.getGamma(),gr.getVega()); }
                            if (ff.hasFirstDepth()) {
                                bid=ff.getFirstDepth().getBidP(); ask=ff.getFirstDepth().getAskP();
                                bidQ=ff.getFirstDepth().getBidQ(); askQ=ff.getFirstDepth().getAskQ();
                                handler.onLadder(key,new com.marketai.market.Ladder(List.of(new com.marketai.market.Ladder.Level(bid,bidQ)),List.of(new com.marketai.market.Ladder.Level(ask,askQ)),now));
                            }
                        }
                        Instant exchange=ltpc.getLtt()>0 ? Instant.ofEpochMilli(ltpc.getLtt()) : Instant.EPOCH;
                        handler.onTick(new MarketTick(key, BigDecimal.valueOf(ltpc.getLtp()),
                                BigDecimal.valueOf(bid), BigDecimal.valueOf(ask), bidQ, askQ,
                                volume, (long)oi, BigDecimal.valueOf(delta),
                                BigDecimal.valueOf(iv), exchange, now));
                    });
                } catch (Exception e) {
                    // Invalid or changed protobuf payload must not generate a trading signal.
                    System.err.println("Unable to decode Upstox feed frame: " + e.getMessage());
                }
            }
            @Override public void onMessage(String message) { }
            @Override public void onClose(int code, String reason, boolean remote) {
                if(socket==this)line(false,"closed "+code+(reason==null||reason.isBlank()?"":" "+reason));
                if(socket==this)log.warn("{}", FeedText.closed(code, reason)); else log.info("Old Upstox price line closed ({})", code);
            }
            @Override public void onError(Exception ex) {
                if(socket==this)line(false,"error "+ex.getClass().getSimpleName());
                System.err.println("Upstox market WebSocket error: " + ex.getMessage());
            }
        };
        socket.connect();
    }

    public synchronized void updateSubscriptions(List<String> add,List<String> remove) {
        if(socket==null||!socket.isOpen()||!connected.get())throw new IllegalStateException("Feed not connected");
        try {
            for(var entry:Map.of("sub",add,"unsub",remove).entrySet()) {
                if(entry.getValue().isEmpty())continue;
                var data=entry.getKey().equals("sub")?Map.of("mode",properties.websocketMode(),"instrumentKeys",entry.getValue()):Map.of("instrumentKeys",entry.getValue());
                String request=mapper.writeValueAsString(Map.of("guid",java.util.UUID.randomUUID().toString(),"method",entry.getKey(),"data",data));
                socket.send(ByteBuffer.wrap(request.getBytes(StandardCharsets.UTF_8)));
            }
        } catch(Exception e){throw new IllegalStateException("Subscription update failed",e);}
    }

    public boolean isConnected() { return connected.get(); }
    /** A normal Upstox account may have two price lines open, and this app uses both (index options and commodities). So the old line must be gone before a new one is asked for: waits 3 seconds at most, then cuts it. */
    private void letOldLineGo() {
        var old=leaving; leaving=null; if(old==null)return;
        try {
            for(int i=0;i<30&&!old.isClosed();i++)Thread.sleep(100);
            if(!old.isClosed())old.closeConnection(1000,"replaced by a new line");
        } catch(InterruptedException e){Thread.currentThread().interrupt();} catch(RuntimeException ignored){}
    }
    public synchronized void disconnect() {
        var old=socket;
        socket=null;
        if(old!=null) leaving=old;
        line(false,"closed by the app to connect again");
        if(old!=null) old.close();
    }
}
