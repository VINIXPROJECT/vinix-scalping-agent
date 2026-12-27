package com.marketai.audit;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Parser for the NSE F&O securities-in-ban file ("Securities in Ban For Date ..." then "1,SYMBOL" rows). */
public final class BanList {
    private BanList() {}

    public static Set<String> parse(String text) {
        var out = new HashSet<String>();
        if (text == null) return out;
        String[] lines = text.split("\\R");
        for (int i = 1; i < lines.length; i++) {
            String[] p = lines[i].trim().split(",");
            if (p.length >= 2 && !p[1].isBlank()) out.add(p[1].trim().toUpperCase(Locale.ROOT));
        }
        return out;
    }
}
