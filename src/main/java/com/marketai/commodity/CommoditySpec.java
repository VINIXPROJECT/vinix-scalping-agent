package com.marketai.commodity;

import java.util.List;

/**
 * One commodity. perPoint = rupees one lot makes or loses when the quoted price moves by 1.
 * inventory: "gas" (US natural gas storage), "oil" (US crude oil stocks) or "" (no weekly inventory report).
 */
public record CommoditySpec(String id, String name, List<String> symbols, double perPoint, double tick, String lot, String quoted, String inventory) {

    public static final List<CommoditySpec> ALL = List.of(
            new CommoditySpec("NATGAS", "Natural Gas Mini", List.of("NATGASMINI"), 250, 0.10, "250 mmBtu", "per mmBtu", "gas"),
            new CommoditySpec("GOLD", "Gold Mini", List.of("GOLDM"), 10, 1, "100 g", "per 10 g", ""),
            new CommoditySpec("ZINC", "Zinc Mini", List.of("ZINCMINI", "ZINCM"), 1000, 0.05, "1,000 kg", "per kg", ""),
            new CommoditySpec("CRUDE", "Crude Oil", List.of("CRUDEOIL"), 100, 1, "100 barrels", "per barrel", "oil"));

    public static CommoditySpec of(String id) { return ALL.stream().filter(s -> s.id().equals(id)).findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown commodity " + id)); }

    /** To the tick, up or down. The small nudge keeps 104.30000001 from becoming the next tick. */
    public double up(double p) { return clean(Math.ceil(p / tick - 1e-6) * tick); }
    public double down(double p) { return clean(Math.floor(p / tick + 1e-6) * tick); }
    private static double clean(double p) { return Math.round(p * 10_000) / 10_000.0; }
}
