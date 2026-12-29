package com.marketai.flow;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
class FlowResearchTest {
 @Test void missingHistoryDoesNotSignal(){assertTrue(FlowResearch.ideas(null,null,null,1,List.of()).isEmpty());}
 @Test void momentumUsesThreeOrderedObservations(){
   var f=FlowSigns.read(new FlowSigns.Input(110,100.0,100.0,60.0,100.0,1000,20.0));
   var t=Instant.parse("2026-12-28T05:00:00Z");
   var a=new FlowResearch.Point(t,100,.3,f);var b=new FlowResearch.Point(t.plusSeconds(60),101,.3,f);var c=new FlowResearch.Point(t.plusSeconds(120),102,.3,f);
   assertTrue(FlowResearch.ideas(a,b,c,1,List.of()).contains(new FlowResearch.Idea("FLOW_MOMENTUM",false)));
   assertTrue(FlowResearch.ideas(c,b,a,1,List.of()).isEmpty());
 }
 @Test void aTradeInsideThePaperLimitsCountsAndAnOverBudgetOneDoesNot(){
   var s=new com.marketai.strategy.ShadowTracker.Shadow();s.strategy=FlowResearch.PAIR;s.version=FlowResearch.VERSION;s.created=Instant.parse("2026-12-29T05:00:00Z");s.closed=s.created.plusSeconds(300);s.facts=new java.util.HashMap<>();s.quantity=65;s.entry=120;s.premiumStop=110;s.riskScale=1;s.asTradedKnown=true;s.asTradedPnlInr=200;
   s.riskStatus="SHADOW_ONLY";assertFalse(FlowResearch.eligible(s));
   s.paperLimit=true;assertFalse(FlowResearch.eligible(s));s.pnlKnown=true;assertTrue(FlowResearch.eligible(s));
   s.overBudget=true;assertFalse(FlowResearch.eligible(s));
 }
 @Test void riskUsesDifferentFamiliesAndHoldingPeriods(){
   var f=FlowSigns.read(new FlowSigns.Input(110,100.0,100.0,60.0,100.0,1000,20.0));
   var t=Instant.parse("2026-12-28T05:00:00Z");
   var a=new FlowResearch.Point(t,100,.3,f);var b=new FlowResearch.Point(t.plusSeconds(60),101,.3,f);
   var momentum=FlowResearch.risk(new FlowResearch.Idea("FLOW_MOMENTUM",false),b,a,1,List.of(),false);
   var reversal=FlowResearch.risk(new FlowResearch.Idea("FLOW_REVERSAL",false),b,a,1,List.of(),false);
   assertEquals("BREAKOUT",momentum.family());assertEquals("RANGE",reversal.family());
   assertEquals(6,momentum.minutes());assertEquals(8,reversal.minutes());assertTrue(momentum.stop()<101);
   assertNull(FlowResearch.risk(new FlowResearch.Idea("ORDER_BLOCK_RETEST",false),b,a,1,List.of(),false));
 }
 @Test void emptyReportHasNoPairs(){assertEquals(0,FlowResearch.report(List.of()).get("pairs"));}
}
