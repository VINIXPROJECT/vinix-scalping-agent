package com.marketai.market;

import com.marketai.domain.Candle;
import com.marketai.domain.MarketTick;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class CandleAggregator {
    private static final class MutableCandle {
        Instant start; BigDecimal open, high, low, close; long volume;
        MutableCandle(Instant start, BigDecimal price, long volume) {
            this.start=start; open=high=low=close=price; this.volume=volume;
        }
        void add(BigDecimal p, long v) {
            high=high.max(p); low=low.min(p); close=p; volume=Math.max(volume, v);
        }
        Candle snapshot() { return new Candle(start,open,high,low,close,volume); }
    }
    private final Map<String, MutableCandle> current = new ConcurrentHashMap<>();
    private final Map<String, Deque<Candle>> history = new ConcurrentHashMap<>();

    public void onTick(MarketTick tick) {
        if (tick.ltp() == null || tick.ltp().signum() <= 0) return;
        long minute = tick.receivedTime().getEpochSecond() / 60 * 60;
        Instant start = Instant.ofEpochSecond(minute);
        current.compute(tick.instrumentKey(), (key, c) -> {
            if (c == null) return new MutableCandle(start, tick.ltp(), tick.volume());
            if (!c.start.equals(start)) {
                history.computeIfAbsent(key, k -> new ArrayDeque<>()).addLast(c.snapshot());
                Deque<Candle> q = history.get(key);
                while (q.size() > 500) q.removeFirst();
                return new MutableCandle(start, tick.ltp(), tick.volume());
            }
            c.add(tick.ltp(), tick.volume());
            return c;
        });
    }

    public java.util.List<Candle> candles(String instrumentKey) {
        Deque<Candle> q = history.getOrDefault(instrumentKey, new ArrayDeque<>());
        java.util.List<Candle> copy = new java.util.ArrayList<>(q);
        MutableCandle c = current.get(instrumentKey);
        if (c != null) copy.add(c.snapshot());
        return copy;
    }
}
