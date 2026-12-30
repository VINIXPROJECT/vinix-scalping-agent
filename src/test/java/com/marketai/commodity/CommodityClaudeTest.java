package com.marketai.commodity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.*;
import java.util.function.Function;

import static com.marketai.commodity.CommodityTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** The switch "Own agents / Claude" on the commodity desk: Claude only says yes or no to a setup that passed everything, and no answer means no trade. */
class CommodityClaudeTest {
    static final ObjectMapper J = new ObjectMapper();
    static JsonNode answer(String s) { try { return J.readTree(s); } catch (Exception e) { throw new IllegalStateException(e); } }
    static final List<Object> asked = new ArrayList<>();

    /** Runs the crude market until the rules want a trade; returns the desk and how often Claude was asked. */
    static Desk run(Function<Object, JsonNode> claude, boolean on) {
        for (long seed = 1; seed <= 30; seed++) {
            var bars = days(seed, 12, 5000, 1); var x = desk(); var l = x.desk().live("CRUDE"); l.contract = new CommodityData.Contract("CRUDE", "K", "CRUDEOIL FUT", LocalDate.of(2027, 1, 19), 100, 1, null, 1);
            x.desk().decider(new CommodityClaude(() -> on, q -> { asked.add(q); return claude.apply(q); }, Runnable::run, 45, x.clock()));
            for (int i = 200; i < bars.size() && x.desk().state().trades.isEmpty(); i++) {
                var end = bars.get(i).time().plusSeconds(300); x.clock().now = end.plusSeconds(4); var d = end.atZone(MarketHours.IST).toLocalDate(); x.desk().hours(new MarketHours.Day(d, d.atTime(9, 0).atZone(MarketHours.IST).toInstant(), d.atTime(23, 30).atZone(MarketHours.IST).toInstant(), true, ""));
                if (l.series == null || i % 100 == 0) for (var t : List.of("gas", "oil")) x.desk().confirmReport(t);
                l.quote = quote(bars.get(i).close(), x.clock().now); x.desk().take(CRUDE, l, bars.subList(Math.max(0, i - 400), i + 1), x.clock().now);
                x.clock().now = x.clock().now.plusSeconds(3); l.quote = quote(bars.get(i).close(), x.clock().now); x.desk().answers(x.clock().now);
            }
            if (!x.desk().state().trades.isEmpty() || !x.desk().state().refusals.stream().filter(r -> r.reason.contains("Claude")).toList().isEmpty()) return x;
        }
        return null;
    }

    @Test void withClaudeOnAYesIsNeededAndItIsRecorded() {
        asked.clear(); var x = run(q -> answer("{\"decision\":\"TAKE\",\"confidence\":0.7,\"reason\":\"Trend and buildup agree\"}"), true); assertNotNull(x);
        var t = x.desk().state().trades.get(0); assertEquals("CLAUDE", t.decidedBy); assertTrue(t.checks.stream().anyMatch(c -> c.name().equals("Claude decision") && c.passed() && c.text().contains("70% sure")));
        assertFalse(asked.isEmpty()); var q = (Map<?, ?>) asked.get(0); assertTrue(q.containsKey("candles") && q.containsKey("stop") && q.containsKey("marketType")); assertEquals(20, ((List<?>) q.get("candles")).size());
        assertEquals("CLAUDE", x.desk().view().get("decider"));
    }
    @Test void aNoOrNoAnswerMeansNoTrade() {
        for (var reply : List.of("{\"decision\":\"SKIP\",\"confidence\":0.8,\"reason\":\"Sideways\"}", "{\"decision\":\"TAKE\",\"confidence\":0.3,\"reason\":\"Not sure\"}", "{\"oops\":1}")) {
            var x = run(q -> answer(reply), true); assertNotNull(x, reply); assertTrue(x.desk().state().trades.isEmpty(), reply);
            assertTrue(x.desk().state().refusals.stream().anyMatch(r -> r.reason.startsWith("Claude decision")), reply);
        }
        var none = run(q -> null, true); assertTrue(none.desk().state().trades.isEmpty()); assertTrue(none.desk().state().refusals.stream().anyMatch(r -> r.reason.contains("No answer")));
    }
    @Test void withOwnAgentsClaudeIsNeverAsked() {
        asked.clear(); var x = run(q -> answer("{\"decision\":\"SKIP\"}"), false); assertNotNull(x); assertTrue(asked.isEmpty()); assertEquals("OWN", x.desk().state().trades.get(0).decidedBy); assertEquals("OWN", x.desk().view().get("decider"));
    }
    @Test void aLateAnswerIsNotTraded() {
        var clock = new Tick(Instant.parse("2026-12-31T05:00:00Z")); var later = new ArrayList<Runnable>();
        var c = new CommodityClaude(() -> true, q -> answer("{\"decision\":\"TAKE\",\"confidence\":0.9,\"reason\":\"ok\"}"), later::add, 45, clock);
        var d = new EmaFibStrategy.Decision(EmaFibStrategy.State.READY, 1, clock.now, clock.now, 100, 99, 103, 1, null, List.of(), "x");
        var v = c.ask("k", "Crude Oil", d, Map.of(), clock.now); assertEquals(CommodityClaude.State.WAITING, v.state); assertTrue(c.due(clock.now.plusSeconds(10)).isEmpty());
        assertEquals(1, c.due(clock.now.plusSeconds(46)).size()); assertEquals(CommodityClaude.State.NO_ANSWER, v.state); later.get(0).run(); assertEquals(CommodityClaude.State.NO_ANSWER, v.state, "the answer came after the limit");
        assertTrue(c.ask("k", "Crude Oil", d, Map.of(), clock.now) == v); assertEquals(1, later.size(), "one question per cross");
    }
}
