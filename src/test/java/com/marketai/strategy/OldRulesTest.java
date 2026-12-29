package com.marketai.strategy;

import com.marketai.ai.*;
import org.junit.jupiter.api.Test;

import java.nio.file.*;
import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** The old rules are compared as they were: their own choice, their own entry check, their own purchases. No later rule may stop or change them. */
class OldRulesTest {
    /** Made-up but fixed pictures of the market. The number below was taken from the program as it was before local-v4. When it changes, the old rules are no longer the old rules. */
    static Random R;
    static double u(double a,double b){return Math.round((a+R.nextDouble()*(b-a))*100)/100.0;}
    static <T> T one(T... x){return x[R.nextInt(x.length)];}
    static Map<String,Object> pic(){ var d=new LinkedHashMap<String,Object>(); double p=25000,r=10; d.put("price",p);d.put("range1m",r); boolean up=R.nextBoolean();
      d.put("regime",one("TREND_UP","TREND_UP","TREND_DOWN","TREND_DOWN","SIDEWAYS","BREAKOUT_TRANSITION","HIGH_VOLATILITY","MIXED","LOW_VOLATILITY"));
      d.put("trend5m",up?one("UP","UP","UP","MIXED"):one("DOWN","DOWN","DOWN","MIXED"));d.put("ema9AboveEma21",R.nextInt(8)==0?!up:up);d.put("ema9SlopeRanges5bars",(up?1:-1)*u(-.1,.8));d.put("priceVsEma21InRanges",(up?1:-1)*u(-.6,2.5));d.put("priceVsVwapInRanges",(up?1:-1)*u(-1,3));d.put("ema9_1m",p-(up?1:-1)*u(-3,8));
      d.put("failedBreakoutAbove",R.nextInt(10)==0);d.put("failedBreakdownBelow",R.nextInt(10)==0);d.put("greenCandlesInARow",R.nextInt(4));d.put("redCandlesInARow",R.nextInt(4));
      d.put("dayHigh",p+u(0,90));d.put("dayLow",p-u(0,90));d.put("prevHigh",p+u(-60,150));d.put("prevLow",p-u(-60,150));d.put("openingRangeHigh",p+u(-60,100));d.put("openingRangeLow",p-u(-60,100));double h=p+u(-3,60),l=p-u(-3,60);d.put("recentHigh20m",h);d.put("recentLow20m",l);d.put("distToRecentHighInRanges",(h-p)/r);d.put("distToRecentLowInRanges",(p-l)/r);
      d.put("lastCandle",new HashMap<>(Map.of("green",R.nextInt(5)==0?!up:up,"bodyShare",u(.1,1),"closePositionInRange",up?u(.4,1):u(0,.6),"rangeInRanges",u(.4,2.5))));
      var f=new LinkedHashMap<String,Object>(); for(String s:List.of("Up","Down")) if(R.nextInt(3)>0){f.put("broken"+s,"Up".equals(s)?p-u(0,20):p+u(0,20));f.put("beyond"+s,u(0,2.8));f.put("brokenAge"+s,(double)R.nextInt(3));f.put("retest"+s,u(-1.3,1));}
      f.put("upperWick",u(0,.5));f.put("lowerWick",u(0,.5));f.put("lastHigh",p+u(0,8));f.put("lastLow",p-u(0,8));f.put("high6",p+u(2,25));f.put("low6",p-u(2,25));f.put("dippedUp",R.nextBoolean());f.put("dippedDown",R.nextBoolean());f.put("turnedUp",R.nextInt(4)>0);f.put("turnedDown",R.nextInt(4)>0);f.put("dipExtremeUp",p-u(4,20));f.put("dipExtremeDown",p+u(4,20));f.put("dipUp",u(0,2));f.put("dipDown",u(0,2));f.put("dayLowBefore",p-u(0,90));f.put("dayHighBefore",p+u(0,90));f.put("lastClose",p);d.put("localFacts",f);
      var os=new ArrayList<Map<String,Object>>(); for(int i=1;i<=6;i++){var o=new LinkedHashMap<String,Object>();o.put("id","c"+i);o.put("type",i<=3?"CE":"PE");o.put("oneLotFitsRisk",R.nextInt(6)>0);o.put("oneLotFitsPaper",true);o.put("spreadPct",u(.1,2.2));o.put("delta",u(.33,.77));o.put("costOfMovePct",u(5,37));o.put("thetaPerMinute",.02);o.put("lot",75);o.put("askQty",R.nextInt(8)==0?50:900);o.put("premiumAsk",u(60,200));o.put("premiumChangeLast5mPct",u(-6,6));o.put("premiumChangeLast1mPct",u(-2,3));os.add(o);} d.put("options",os);d.put("minutesLeftForNewScalps",100.0);d.put("daysToExpiry",(double)R.nextInt(6)); if(R.nextInt(6)==0)d.put("waitedFor",Map.of("direction",up?"CALL":"PUT","level",p,"askedMinutesAgo",2,"yourReason","x")); return d;}

    @Test void theOldRulesDecideAsBeforeLocalV4() {
        R = new Random(7); long sum = 17; int buys = 0, passed = 0, refusedToday = 0;
        for (int i = 0; i < 20000; i++) {
            var d = pic(); var x = LocalAgents.scalp(d, true, LocalRules.OLD); sum = 31 * sum + Objects.hash(x.take(), x.waiting(), x.put(), x.optionId(), x.family(), x.setup(), x.skipCode(), x.stop(), x.target(), x.timeStopMinutes(), x.confidence()); if (!x.take()) continue; buys++;
            var p = new ScalpIndicators.Snap(d, 25000, 10, 20, R.nextInt(3) == 0 ? List.of("broke the 20-minute high") : List.of()); Double five = R.nextInt(20) == 0 ? null : (Double) u(-6, 6), one = u(-1, 2); String no = ScalpEntryValidator.checkBefore(x, p, five); sum = 31 * sum + Objects.hash(ScalpFamily.of(x, p, true), no == null ? "" : no.split(":")[0]);
            if (no == null) { passed++; if (ScalpEntryValidator.check(x, p, five, one) != null) refusedToday++; }
        }
        assertTrue(buys > 300 && passed > 100, buys + " " + passed); assertTrue(refusedToday > 20, "today's check would have stopped many of them, which is why they have their own"); assertEquals(-7799274869830138903L, sum);
    }

    static ScalpAi.Decision buy(boolean put, String option, double stop) { return new ScalpAi.Decision(true, .7, option, stop, put ? 90 : 110, 9, "LOCAL x", put, null, null, false, Double.NaN, 0, "BREAKOUT"); }
    static RuleTrials.Wish wish(LocalRules r, boolean put, String option, double stop, String kind) { return new RuleTrials.Wish(r, buy(put, option, stop), kind); }
    static final LocalRules NOW = LocalRules.NOW, OLD = LocalRules.OLD, B5 = LocalRules.ALL.get(2);
    static double of(RuleTrials.Purchase p, LocalRules r) { return p.facts().get(r.fact()); }

    @Test void theSameChoiceIsBoughtOnce() {
        var l = RuleTrials.purchases(List.of(wish(NOW, false, "c1", 95, "BREAKOUT"), wish(OLD, false, "c1", 95, "BREAKOUT")), (r, put) -> false); assertEquals(1, l.size()); assertEquals(1.0, of(l.get(0), NOW)); assertEquals(1.0, of(l.get(0), OLD)); assertEquals(0.0, of(l.get(0), B5), "it looked and did not want it");
    }
    @Test void anotherOptionStopOrKindIsAPurchaseOfItsOwn() {
        for (var old : List.of(wish(OLD, false, "c2", 95, "BREAKOUT"), wish(OLD, false, "c1", 94, "BREAKOUT"), wish(OLD, false, "c1", 95, "RETEST"))) {
            var l = RuleTrials.purchases(List.of(wish(NOW, false, "c1", 95, "BREAKOUT"), old), (r, put) -> false); assertEquals(2, l.size()); assertEquals(1.0, of(l.get(0), NOW)); assertEquals(RuleTrials.APART, of(l.get(0), OLD), "it bought the move in its own way: neither a loss avoided nor a win missed"); assertEquals(RuleTrials.APART, of(l.get(1), NOW)); assertEquals(1.0, of(l.get(1), OLD)); assertFalse(l.get(1).wants(NOW));
        }
        var sides = RuleTrials.purchases(List.of(wish(NOW, false, "c1", 95, "BREAKOUT"), wish(OLD, true, "c4", 105, "BREAKOUT")), (r, put) -> false); assertEquals(0.0, of(sides.get(0), OLD), "it chose the other side");
    }
    @Test void aTradeOfTheNewRulesDoesNotHoldTheOldOnesBack() {
        var day = LocalDate.of(2026, 12, 30); var open = trade(1, "OPEN", Map.of(NOW.fact(), 1.0, OLD.fact(), .5)); var mine = List.of(open);
        assertTrue(RuleTrials.busy(mine, NOW, false, day, 12)); assertFalse(RuleTrials.busy(mine, NOW, true, day, 12), "the other side is free"); assertFalse(RuleTrials.busy(mine, OLD, false, day, 12));
        var l = RuleTrials.purchases(List.of(wish(NOW, false, "c1", 95, "BREAKOUT"), wish(OLD, false, "c1", 95, "BREAKOUT")), (r, put) -> RuleTrials.busy(mine, r, put, day, 12)); assertEquals(1, l.size()); assertEquals(RuleTrials.APART, of(l.get(0), NOW)); assertEquals(1.0, of(l.get(0), OLD)); assertTrue(RuleTrials.purchases(List.of(wish(NOW, false, "c1", 95, "BREAKOUT")), (r, put) -> RuleTrials.busy(mine, r, put, day, 12)).isEmpty());
        var many = new ArrayList<ShadowTracker.Shadow>(); for (int i = 0; i < 12; i++) many.add(trade(i, "CLOSED", Map.of(NOW.fact(), 1.0, OLD.fact(), 0.0))); assertTrue(RuleTrials.busy(many, NOW, false, day, 12), "its own limit for the day"); assertFalse(RuleTrials.busy(many, OLD, false, day, 12)); assertFalse(RuleTrials.busy(many, NOW, false, day.plusDays(1), 12));
    }
    static ShadowTracker.Shadow trade(int i, String status, Map<String, Double> facts) { var s = ExitTrialsTest.done(i, 1, 0, null); s.status = status; s.created = Instant.parse("2026-12-30T05:00:00Z").plusSeconds(i); s.facts = new HashMap<>(facts); return s; }

    @Test void whatASetCouldNotChooseCountsForNobody() {
        var a = ExitTrialsTest.done(1, 1, 1, null); a.facts = new HashMap<>(Map.of(NOW.fact(), 1.0, OLD.fact(), .5, RuleTrials.CANDLE, 5.0)); var b = ExitTrialsTest.done(2, 1, -1, null); b.facts = new HashMap<>(Map.of(NOW.fact(), .5, OLD.fact(), 1.0, RuleTrials.CANDLE, 5.0)); var c = ExitTrialsTest.done(3, 1, -1, null); c.facts = new HashMap<>(Map.of(NOW.fact(), 0.0, OLD.fact(), 1.0, RuleTrials.CANDLE, 9.0));
        var r = RuleTrials.report(List.of(a, b, c)); assertEquals(2, r.get("setups"), "two purchases of one move are one setup"); var rows = (List<?>) r.get("rows"); var now = (Map<?, ?>) rows.get(0); var old = (Map<?, ?>) rows.get(1);
        assertEquals(1, now.get("trades")); assertEquals(2, now.get("setups")); assertEquals(1.0, (double) now.get("avoidedLossR"), 1e-9, "only the one it refused"); assertEquals(2, old.get("trades")); assertEquals(0, old.get("missedWins"));
    }
    @Test void theOldEntryCheckLooksAtFiveMinutesOnly() {
        R = new Random(1); var d = new LinkedHashMap<String, Object>(Map.of("regime", "TREND_UP", "trend5m", "UP", "priceVsVwapInRanges", 1.0, "priceVsEma21InRanges", 1.0)); var p = new ScalpIndicators.Snap(d, 100, 1, 0, List.of("broke the 20-minute high")); var x = buy(false, "c1", 99);
        assertNull(ScalpEntryValidator.checkBefore(x, p, 2.0)); assertNotNull(ScalpEntryValidator.check(x, p, 2.0, -.1)); assertNotNull(ScalpEntryValidator.check(x, p, 2.0, null)); assertNotNull(ScalpEntryValidator.checkBefore(x, p, -.1), "its own demand stays");
    }
    @Test void everySetIsCheckedByItsOwnRule() throws Exception {
        String s = Files.readString(Path.of("src/main/java/com/marketai/autonomy/AgentRunner.java")).replace("\r\n", "\n"); int a = s.indexOf("    private void rulesLook("), b = s.indexOf("\n    }\n", a); String body = s.substring(a, b); assertTrue(body.contains("entryProblem(l,dec,rules.oldPremium())")); assertFalse(body.contains("entryProblem(l,dec)")); assertTrue(s.contains("entryProblem(l,dec,!com.marketai.flow.FlowResearch.PAIR.equals(name))"), "order-flow rules keep the check they were made under");
        var n = new RuleTrials.Stops(); var t = Instant.parse("2026-12-30T05:00:00Z"); n.said(OLD, null, t); n.said(OLD, "LOW_ROOM: x", t); assertEquals(2, n.view(t).get(1).get("wanted")); assertEquals(1, n.view(t).get(1).get("refused")); assertEquals(0, n.view(t.plusSeconds(86400)).get(1).get("wanted"));
    }
}
