package com.marketai.autonomy;

import com.marketai.ai.AiTrader;
import com.marketai.audit.AuditConfig;
import com.marketai.strategy.ShadowTracker;
import org.junit.jupiter.api.Test;

import java.nio.file.*;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class CrossOnceTest {
    static final String ID = "50/200|DOWN|2026-12-29T07:35:00Z";
    static ShadowTracker.Shadow trade(String strategy, String index, String id) { var s = new ShadowTracker.Shadow(); s.strategy = strategy; s.underlyingKey = index; s.crossId = id; return s; }
    @Test void oneCrossGivesOnePaperTrade() {
        String x = AiTrader.LAB_CROSS; assertFalse(AgentRunner.crossTraded(Stream.of(), x, "B", ID)); assertTrue(AgentRunner.crossTraded(Stream.of(trade(x, "B", ID)), x, "B", ID));
        assertFalse(AgentRunner.crossTraded(Stream.of(trade(x, "B", "50/200|UP|2026-12-28T07:35:00Z"), trade(x, "N", ID), trade(AiTrader.LAB_EMA, "B", ID)), x, "B", ID), "an older cross, another index and another rule do not count");
        assertTrue(AgentRunner.crossTraded(Stream.of(), x, "B", null), "a cross without a name is never traded");
    }
    @Test void theLowerChargesLimitIsForPaperOnly() {
        assertEquals(0.8, AgentRunner.PAPER_NET_RR, 1e-9); var c = AuditConfig.defaults(); assertEquals(1.2, c.minNetRR, 1e-9); assertEquals(0.8, c.paperMinNetRR, 1e-9);
    }
    /** The path of the paper tests must not contain a way to an order, whatever is changed around it later. */
    @Test void aCrossCanNeverBecomeARealOrder() throws Exception {
        assertTrue(AiTrader.LAB_CROSS.startsWith(AiTrader.LAB_PREFIX)); assertTrue(AiTrader.isIdea(AiTrader.LAB_CROSS)); assertTrue(ShadowTracker.isCrewCopy(AiTrader.LAB_CROSS)); assertFalse(AiTrader.LAB_CROSS.startsWith(AiTrader.SCALP));
        String src = Files.readString(Path.of("src/main/java/com/marketai/autonomy/AgentRunner.java")).replace("\r\n", "\n");
        for (String start : new String[]{"    private String testPaper(", "    private void labLook("}) {
            int a = src.indexOf(start), b = src.indexOf("\n    }\n", a); assertTrue(a > 0 && b > a, start); String body = src.substring(a, b);
            for (String order : new String[]{"paper.approve", "paper.candidate", "execution", "autoTrade", "submitBuy", "placeOrder"}) assertFalse(body.contains(order), start + " reaches " + order);
        }
        for (String f : new String[]{"CrossRule", "CrossStats", "SignalDesk"}) { String s = Files.readString(Path.of("src/main/java/com/marketai/signal/" + f + ".java")); assertFalse(s.contains("broker") || s.contains("PaperController"), f); }
    }
}
