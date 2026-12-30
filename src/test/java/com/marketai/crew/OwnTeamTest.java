package com.marketai.crew;

import com.marketai.ai.ScalpAi;
import org.junit.jupiter.api.Test;

import java.nio.file.*;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** The live view of the app's own agents: where a look ended, in plain words, and nothing that could touch a trade. */
class OwnTeamTest {
    static final Instant T = Instant.parse("2026-12-30T05:00:00Z"); static final Map<String, Object> UP = Map.of("regime", "TREND_UP", "trend5m", "UP");
    static ScalpAi.Decision no(String code, String why) { return new ScalpAi.Decision(false, .5, "", Double.NaN, Double.NaN, 0, why, false, code); }
    static ScalpAi.Decision buy() { return new ScalpAi.Decision(true, .7, "c1", 99, 103, 9, "LOCAL breakout call: a level broke (rule score 70 of 100, not a chance of winning)", false, null, null, false, Double.NaN, 0, null); }
    static Object of(OwnTeam t, String agent, String key, String idle, Instant now) { return t.lane(idle, now).stream().filter(a -> agent.equals(a.get("name"))).findFirst().orElseThrow().get(key); }

    @Test void aRestartDoesNotHideWhatWasBoughtToday() {
        var l = new ArrayList<com.marketai.strategy.ShadowTracker.Shadow>(); for (var x : List.of(com.marketai.ai.AiTrader.SCALP, com.marketai.ai.AiTrader.SCALP, com.marketai.ai.AiTrader.FLOW_SCALP)) { var s = new com.marketai.strategy.ShadowTracker.Shadow(); s.strategy = x; s.created = T.minusSeconds(600L * (l.size() + 1)); l.add(s); }
        l.get(1).created = T.minusSeconds(86_400); var t = new OwnTeam(); assertEquals(0, t.today(T).get("bought"), "nothing is in memory after a start"); var lane = t.lane(null, T); assertEquals(1, t.today(T, l, lane).get("bought"), "yesterday's trade and the other scalper's do not count");
        l.get(0).symbol = "SENSEX 82200.0 PE 2026-12-31"; l.get(0).status = "CLOSED"; l.get(0).outcome = "Target"; l.get(0).asTradedKnown = true; l.get(0).asTradedOutcome = "Premium stop"; l.get(0).asTradedPnlInr = -156; var one = (Map<?, ?>) ((List<?>) t.today(T, l, List.of()).get("trades")).get(0); assertEquals("SENSEX 82200 put", one.get("name")); assertEquals("Stop hit", one.get("ended"), "how the option was sold, not where the index went later"); assertEquals(-156.0, (double) one.get("net"), 1e-9); assertEquals(false, one.get("open"));
        assertTrue(lane.stream().anyMatch(a -> OwnTeam.TRADER.equals(a.get("name")) && String.valueOf(a.get("text")).startsWith("Bought 1 today")), lane.toString()); assertNull(t.today(T).get("since")); t.look("NIFTY", UP, no("NO_CONFIRMATION", "LOCAL pullback call: no"), null, null, null, T); assertEquals(T.toString(), t.today(T).get("since"));
    }

    @Test void aLookEndsAtTheAgentThatStoppedIt() {
        var t = new OwnTeam();
        assertEquals(OwnTeam.SETUP, t.look("NIFTY", UP, no("NO_CONFIRMATION", "LOCAL pullback call: there was no real pullback to the averages"), null, null, null, T).agent());
        var quiet = t.look("NIFTY", Map.of("regime", "LOW_VOLATILITY"), no("SIDEWAYS", "LOCAL: the market is barely moving: wait until it wakes up"), null, null, null, T); assertEquals(OwnTeam.MARKET, quiet.agent()); assertEquals("Very quiet market", quiet.market());
        assertEquals(OwnTeam.SETUP, t.look("NIFTY", Map.of("regime", "SIDEWAYS"), no("SIDEWAYS", "LOCAL range call: price is in the middle of the range"), null, null, null, T).agent(), "the same code, but a setup was looked for");
        var o = t.look("NIFTY", UP, no("PREMIUM_NOT_CONFIRMING", "LOCAL breakout call: a level broke, but the option is not rising"), null, null, null, T); assertEquals(OwnTeam.OPTION, o.agent()); assertEquals("The option is not rising", o.text()); assertEquals("Breakout call: a level broke", o.steps().get(2).text());
        var late = t.look("NIFTY", UP, buy(), OwnTeam.ENTRY, "the price moved", "NIFTY 24500 CE", T); assertEquals(OwnTeam.ENTRY, late.agent()); assertEquals("STOPPED", late.result()); assertEquals(5, late.steps().size());
        var got = t.look("NIFTY", UP, buy(), null, null, "NIFTY 24500 CE", T); assertEquals("BOUGHT", got.result()); assertEquals(6, got.steps().size()); assertEquals("Bought NIFTY 24500 CE on paper", got.text()); assertEquals("Breakout call: a level broke (rule score 70 of 100)", got.steps().get(2).text());
        var day = t.today(T); assertEquals(6, day.get("looks")); assertEquals(1, day.get("bought")); assertEquals(Map.of(OwnTeam.SETUP, 2, OwnTeam.MARKET, 1, OwnTeam.OPTION, 1, OwnTeam.ENTRY, 1), day.get("stops"));
    }
    @Test void aWaitIsShownAsAWait() {
        var t = new OwnTeam(); var w = new ScalpAi.Decision(false, 0, "", Double.NaN, Double.NaN, 0, "LOCAL breakout call: price is just short of a level", false, null, null, true, 24512, 8, null);
        assertEquals("WAITING", t.look("NIFTY", UP, w, null, null, null, T).result()); assertEquals("STOPPED", t.look("NIFTY", UP, w, null, "Wanted to wait for a level, but it is too far away", null, T).result());
    }
    @Test void theSameAnswerIsCountedNotListedAgain() {
        var t = new OwnTeam(); for (int i = 0; i < 5; i++) { t.look("NIFTY", UP, no("X", "no trend"), null, null, null, T.plusSeconds(60 * i)); t.look("SENSEX", UP, no("X", "no trend"), null, null, null, T.plusSeconds(60 * i)); }
        var l = t.trips(T.plusSeconds(240)); assertEquals(2, l.size()); assertEquals(5, l.get(0).times()); assertEquals(T, l.get(0).first()); assertEquals(10, t.today(T).get("looks"));
        for (int i = 0; i < 100; i++) t.look("NIFTY", UP, no("X", "reason " + i), null, null, null, T); assertEquals(OwnTeam.TRIPS, t.trips(T).size());
    }
    @Test void anAgentThatIsNotReachedDoesNotLookBusy() {
        var t = new OwnTeam(); t.ready("NIFTY", UP, T); t.look("NIFTY", UP, no("X", "no trend"), null, null, null, T);
        assertEquals("WORKING", of(t, OwnTeam.SETUP, "state", null, T)); assertEquals("WAITING", of(t, OwnTeam.OPTION, "state", null, T)); assertEquals("WAITING", of(t, OwnTeam.SETUP, "state", null, T.plusSeconds(200)));
        assertEquals("RESTING", of(t, OwnTeam.SETUP, "state", "The market is closed", T)); assertEquals("The market is closed", of(t, OwnTeam.SETUP, "text", "The market is closed", T));
    }
    @Test void missingAndOddPricesAreShown() {
        var t = new OwnTeam(); t.blocked("NIFTY", "The candles of the index are missing", T); assertEquals("NO_DATA", t.indices(T).get(0).get("state")); assertTrue(String.valueOf(of(t, OwnTeam.DATA, "text", null, T)).contains("missing"));
        t.ready("NIFTY", UP, T.plusSeconds(20)); assertEquals("READY", t.indices(T.plusSeconds(20)).get(0).get("state"));
        t.odd("NIFTY", "The index jumped", T.plusSeconds(40)); t.ready("NIFTY", UP, T.plusSeconds(60)); assertEquals("NO_DATA", t.indices(T.plusSeconds(60)).get(0).get("state"), "the refused candle is not looked at again");
        t.ready("NIFTY", UP, T.plusSeconds(120)); assertEquals("READY", t.indices(T.plusSeconds(120)).get(0).get("state"));
        t.busy("NIFTY", "Already in a paper trade on this index", T.plusSeconds(140)); assertEquals("BUSY", t.indices(T.plusSeconds(140)).get(0).get("state"));
    }
    @Test void aNewDayStartsEmpty() {
        var t = new OwnTeam(); t.look("NIFTY", UP, buy(), null, null, null, T); t.round("Level watcher", T); var next = T.plusSeconds(86400);
        assertEquals(0, t.today(next).get("looks")); assertTrue(t.trips(next).isEmpty() && t.indices(next).isEmpty()); assertNull(t.lastRound("Level watcher", next));
    }
    @Test void theViewCannotTouchATrade() throws Exception {
        String src = Files.readString(Path.of("src/main/java/com/marketai/autonomy/AgentRunner.java")).replace("\r\n", "\n"); int a = src.indexOf("    @GetMapping(\"/own-team\")"), b = src.indexOf("\n    }\n", a); assertTrue(a > 0 && b > a); String body = src.substring(a, b);
        for (String x : List.of("paper.", "execution", "track(", "pendingSetups.take", "executeScalp", "autoTrade")) assertFalse(body.contains(x), x);
        assertTrue(src.contains("private void own(java.util.function.Consumer<com.marketai.crew.OwnTeam> tell){try{if(own!=null)tell.accept(own);}catch(RuntimeException ignored){}}"), "an error in the view never reaches the scalper");
    }
}
