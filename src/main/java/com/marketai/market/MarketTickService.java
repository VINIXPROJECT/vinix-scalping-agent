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
    public void clear(java.util.Collection<String> keys){keys.forEach(latest::remove);keys.forEach(ladders::remove);}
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
    private final FeedLine line = new FeedLine();
    public FeedLine line() { return line; }
    @Override public void onLine(boolean up,String why) { line.change(up,why,java.time.Instant.now()); }
    private final Map<String, Ladder> ladders = new ConcurrentHashMap<>();
    @Override public void onLadder(String key,Ladder ladder) { ladders.put(key,ladder); }
    /** Null when never sent or older than five seconds: depth is only worth something while it stands. */
    public Ladder ladder(String key) { var l=ladders.get(key); return l==null||l.at().isBefore(java.time.Instant.now().minusSeconds(5))?null:l; }
    /** The order book as last sent, however old: its age is judged by the one who uses it (see Moment). */
    public Ladder lastLadder(String key) { return ladders.get(key); }
    public MarketTick latest(String key) { return latest.get(key); }
    public Map<String, MarketTick> snapshot() { return Map.copyOf(latest); }
}
