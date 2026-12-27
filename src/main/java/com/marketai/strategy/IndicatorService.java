package com.marketai.strategy;

import com.marketai.domain.Candle;
import com.marketai.domain.Indicators;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

@Service
public class IndicatorService {
    public Indicators calculate(List<Candle> candles) {
        if (candles == null || candles.size() < 21) return null;
        BigDecimal close = candles.get(candles.size()-1).close();
        BigDecimal ema9 = ema(candles, 9);
        BigDecimal ema20 = ema(candles, 20);
        BigDecimal rsi = rsi(candles, 14);
        BigDecimal vwap = vwap(candles);
        BigDecimal relVol = relativeVolume(candles, 20);
        return new Indicators(close, vwap, ema9, ema20, rsi, relVol);
    }

    private BigDecimal ema(List<Candle> c, int period) {
        double k = 2.0 / (period + 1);
        double value = c.get(0).close().doubleValue();
        for (int i=1;i<c.size();i++) value = c.get(i).close().doubleValue()*k + value*(1-k);
        return BigDecimal.valueOf(value);
    }

    private BigDecimal rsi(List<Candle> c, int period) {
        double gain=0, loss=0;
        int start=Math.max(1,c.size()-period);
        for (int i=start;i<c.size();i++) {
            double change=c.get(i).close().doubleValue()-c.get(i-1).close().doubleValue();
            if (change>0) gain+=change; else loss-=change;
        }
        if (loss==0) return BigDecimal.valueOf(100);
        return BigDecimal.valueOf(100-(100/(1+(gain/loss))));
    }

    private BigDecimal vwap(List<Candle> c) {
        BigDecimal pv=BigDecimal.ZERO, vol=BigDecimal.ZERO;
        for (Candle x:c) {
            BigDecimal typical=x.high().add(x.low()).add(x.close())
                    .divide(BigDecimal.valueOf(3), 8, RoundingMode.HALF_UP);
            BigDecimal v=BigDecimal.valueOf(Math.max(0,x.volume()));
            pv=pv.add(typical.multiply(v)); vol=vol.add(v);
        }
        return vol.signum()==0 ? c.get(c.size()-1).close() : pv.divide(vol, 8, RoundingMode.HALF_UP);
    }

    private BigDecimal relativeVolume(List<Candle> c, int period) {
        int from=Math.max(0,c.size()-period-1);
        double avg=0;
        int n=0;
        for(int i=from;i<c.size()-1;i++){avg+=c.get(i).volume();n++;}
        if(n==0 || avg==0) return BigDecimal.ZERO;
        return BigDecimal.valueOf(c.get(c.size()-1).volume()/(avg/n));
    }
}
