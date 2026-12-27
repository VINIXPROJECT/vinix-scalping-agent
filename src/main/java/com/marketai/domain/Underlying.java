package com.marketai.domain;

public enum Underlying {
    NIFTY("NIFTY", "NSE_INDEX|Nifty 50"),
    BANKNIFTY("BANKNIFTY", "NSE_INDEX|Nifty Bank");

    private final String symbol;
    private final String instrumentKey;

    Underlying(String symbol, String instrumentKey) {
        this.symbol = symbol;
        this.instrumentKey = instrumentKey;
    }
    public String symbol() { return symbol; }
    public String instrumentKey() { return instrumentKey; }
}
