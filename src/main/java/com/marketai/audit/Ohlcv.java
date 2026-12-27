package com.marketai.audit;

import java.time.Instant;

/** One candle. time is the candle START. Index candles carry volume 0. */
public record Ohlcv(Instant time, double open, double high, double low, double close, double volume, double oi) {}
