package com.marketai.signal;

import com.marketai.audit.Ohlcv;
import java.util.List;

/** Conservative research defaults; calibrate by instrument before deployment. */
public final class MarketDataQualityGuard {
    private MarketDataQualityGuard() {}
    public static String problem(List<Ohlcv> bars, boolean volumeRequired) {
        if (bars.size() < 20) return "INSUFFICIENT_DATA";
        int zero = 0, flat = 0, streak = 0;
        for (int i = 0; i < bars.size(); i++) {
            var b = bars.get(i);
            if (!Double.isFinite(b.open()) || !Double.isFinite(b.close()) || !Double.isFinite(b.high()) || !Double.isFinite(b.low()) || b.low() <= 0 || b.high() < Math.max(b.open(), b.close()) || b.low() > Math.min(b.open(), b.close())) return "INVALID_CANDLE";
            if (i > 0 && !b.time().equals(bars.get(i-1).time().plusSeconds(60))) return "MISSING_CANDLES";
            if (volumeRequired && (!Double.isFinite(b.volume()) || b.volume() < 0)) return "INVALID_VOLUME";
            if (b.volume() <= 0) { zero++; streak++; } else streak = 0;
            if (volumeRequired && streak >= 5) return "ZERO_VOLUME_CANDLES";
            if (b.high() == b.low()) flat++;
        }
        if (volumeRequired && zero > bars.size() * .2) return "LOW_FUTURES_VOLUME";
        if (flat > bars.size() * .2) return "INSUFFICIENT_PRICE_MOVEMENT";
        return null;
    }
}
