package com.marketai.commodity;

import java.util.Map;

/**
 * A sell is the buying rule in the mirrored market, so the rule describes what it saw as if it were a rise. This gives the sentence for what really happened. A sentence that is not known, or
 * that is already about a sell, stays as it is, so it may be asked twice. Words only: no rule reads them. Pure.
 */
final class SellWords {
    private SellWords() { }
    private static final Map<String, String> OF = Map.ofEntries(
            Map.entry("Bullish engulfing candle", "Bearish engulfing candle"), Map.entry("Morning star", "Evening star"), Map.entry("Hammer", "Shooting star"), Map.entry("Strong bullish candle", "Strong bearish candle"),
            Map.entry("Price pulled back to the crossing price and turned up again", "Price came back up to the crossing price and turned down again"),
            Map.entry("Came back to the 20 EMA and turned up again", "Came back up to the 20 EMA and turned down again"),
            Map.entry("Closed above the day's average price again", "Closed below the day's average price again"), Map.entry("Touched the day's average price and held it", "Touched the day's average price and stayed below it"),
            Map.entry("The 9 EMA crossed above the 21 EMA", "The 9 EMA crossed below the 21 EMA"), Map.entry("First close above the opening range", "First close below the opening range"),
            Map.entry("Closed above an earlier top with volume", "Closed below an earlier bottom with volume"), Map.entry("Broke an earlier bottom and closed back above it", "Broke an earlier top and closed back below it"),
            Map.entry("Turned up at the lower edge of the range", "Turned down at the upper edge of the range"));

    static String of(String said) {
        if (said == null) return null; var known = OF.get(said); if (known != null) return known;
        if (said.startsWith("Estimated buying pressure")) return said.replace("buying pressure", "selling pressure");
        return said.startsWith("New buyers are coming in") ? said.replace("New buyers", "New sellers") : said;
    }
}
