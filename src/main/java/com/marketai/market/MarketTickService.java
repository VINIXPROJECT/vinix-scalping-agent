package com.marketai.market;

import com.marketai.domain.MarketTick;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class MarketTickService implements MarketTickHandler {
    private final Map<String, MarketTick> latest = new ConcurrentHashMap<>();
    private final Map<String, MarketTick> retained = new ConcurrentHashMap<>();
    public MarketTick lastKnown(String key){return retained.get(key);}
    private final CandleAggregator aggregator;
    public MarketTickService(CandleAggregator aggregator) { this.aggregator=aggregator; }
    @Override public void onTick(MarketTick tick) {
        latest.compute(tick.instrumentKey(),(k,old)->old==null||!tick.exchangeTime().isBefore(old.exchangeTime())?tick:old);
        retained.compute(tick.instrumentKey(), (k,old)->old==null || !tick.exchangeTime().isBefore(old.exchangeTime()) ? tick : old);
        aggregator.onTick(tick);
        for (var l : listeners) try { l.accept(tick); } catch (RuntimeException ignored) { } // a listener can never hold up prices
    }
    public void clear(java.util.Collection<String> keys){keys.forEach(latest::remove);}
    public MarketTick fresh(String key) { var t=latest.get(key); var now=java.time.Instant.now(); return t!=null && t.ltp().signum()>0 && java.time.Duration.between(t.receivedTime(),now).abs().toMillis()<=5000 && java.time.Duration.between(t.exchangeTime(),now).abs().toMillis()<=10000 ? t:null; }
    /** Time decay (per day), gamma and vega of an option, as last sent by the feed. */
    public record Greeks(double theta,double gamma,double vega,java.time.Instant at) {}
    private final Map<String, Greeks> greeks = new ConcurrentHashMap<>();
    @Override public void onGreeks(String key,double theta,double gamma,double vega) { greeks.put(key,new Greeks(theta,gamma,vega,java.time.Instant.now())); }
    /** Null when the feed never sent them or not within the last two minutes. */
    public Greeks greeks(String key) { var g=greeks.get(key); return g==null||g.at().isBefore(java.time.Instant.now().minusSeconds(120))?null:g; }
    private final java.util.List<java.util.function.Consumer<MarketTick>> listeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** Called after every update, on the feed's own thread: keep it short. */
    public void listen(java.util.function.Consumer<MarketTick> l) { listeners.add(l); }
    /** What the full feed says about a share or future besides its price. Zero = not sent. */
    public record Book(double average,double buyers,double sellers,double previousClose,java.time.Instant at) {}
    private final Map<String, Book> books = new ConcurrentHashMap<>();
    @Override public void onBook(String key,double average,double buyers,double sellers,double previousClose) { books.put(key,new Book(average,buyers,sellers,previousClose,java.time.Instant.now())); }
    /** Null when never sent or not within the last three minutes. */
    public Book book(String key) { var b=books.get(key); return b==null||b.at().isBefore(java.time.Instant.now().minusSeconds(180))?null:b; }
    public MarketTick latest(String key) { return latest.get(key); }
    public Map<String, MarketTick> snapshot() { return Map.copyOf(latest); }
}
