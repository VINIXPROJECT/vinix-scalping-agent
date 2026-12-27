package com.marketai.crew;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class NewsFeedTest {
    static final String RSS = """
            <?xml version="1.0"?><rss version="2.0"><channel><title>x</title>
            <item><title>Sensex, Nifty fall as crude surges</title><pubDate>Tue, 22 Dec 2026 09:30:00 +0530</pubDate></item>
            <item><title>Bank Nifty ends higher on RBI cheer</title><pubDate>Tue, 22 Dec 2026 10:00:00 +0530</pubDate></item>
            <item><title>Cricket final today</title><pubDate>Tue, 22 Dec 2026 10:05:00 +0530</pubDate></item>
            <item><title>Old market news</title><pubDate>Mon, 14 Dec 2026 10:00:00 +0530</pubDate></item>
            <item><title></title></item></channel></rss>""";

    @Test void readsRssTitlesAndDates() {
        var items = NewsFeed.parse(RSS, "example.com");
        assertEquals(4, items.size(), "the item without a title is dropped");
        assertEquals(Instant.parse("2026-12-22T04:00:00Z"), items.get(0).at());
        assertEquals("example.com", items.get(0).source());
    }

    @Test void badOrDangerousXmlGivesAnEmptyList() {
        assertTrue(NewsFeed.parse("not xml", "x").isEmpty());
        assertTrue(NewsFeed.parse("<!DOCTYPE a [<!ENTITY b SYSTEM \"file:///etc/passwd\">]><rss><channel><item><title>&b;</title></item></channel></rss>", "x").isEmpty());
    }

    @Test void picksOwnHeadlinesFirstThenMarketNewsAndDropsOldAndUnrelated() {
        var now = Instant.parse("2026-12-22T06:00:00Z");
        var out = NewsFeed.pick(NewsFeed.parse(RSS, "example.com"), "BANKNIFTY", 8, now);
        assertEquals(2, out.size(), "cricket is unrelated, the week-old item is too old");
        assertTrue(out.get(0).startsWith("Bank Nifty ends higher"), "about this index first");
        assertTrue(out.get(1).startsWith("Sensex, Nifty fall"));
        assertTrue(out.get(0).contains("min ago") || out.get(0).contains("h ago"));
    }

    @Test void limitsTheCountAndRemovesDuplicates() {
        var now = Instant.parse("2026-12-22T06:00:00Z");
        var items = List.of(new NewsFeed.Item("Nifty up", now.minusSeconds(60), "a"), new NewsFeed.Item("NIFTY UP!", now.minusSeconds(120), "b"),
                new NewsFeed.Item("Nifty rally extends", now.minusSeconds(180), "c"));
        assertEquals(2, NewsFeed.pick(items, "NIFTY", 8, now).size(), "same title in two feeds is shown once");
        assertEquals(1, NewsFeed.pick(items, "NIFTY", 1, now).size());
    }

    @Test void keywordsForIndicesAndStocks() {
        assertTrue(NewsFeed.keywordsFor("BANKNIFTY").contains("bank nifty"));
        assertTrue(NewsFeed.keywordsFor("SENSEX").contains("sensex"));
        assertEquals(List.of("reliance"), NewsFeed.keywordsFor("RELIANCE"));
        assertTrue(NewsFeed.keywordsFor(null).isEmpty());
    }
}
