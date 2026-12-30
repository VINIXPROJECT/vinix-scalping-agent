package com.marketai.crew;

import com.marketai.ai.AiTrader;
import com.marketai.broker.RiskLimits;
import com.marketai.commodity.PaperTrade;
import com.marketai.flow.FlowResearch;
import com.marketai.phase4.Journal;
import com.marketai.strategy.ShadowTracker;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.time.*;
import java.util.*;

/** Also executable without Maven using the application jar's dependencies. */
public final class AgentIntelligenceChecks {
    private static final Instant NOW=Instant.parse("2026-12-30T06:00:00Z");
    private static void check(boolean b,String why){if(!b)throw new AssertionError(why);}
    private static void near(Double a,double b,String why){check(a!=null&&Math.abs(a-b)<1e-9,why+": "+a+" != "+b);}
    static ShadowTracker.Shadow trade(){var s=new ShadowTracker.Shadow();s.id=UUID.randomUUID();s.symbol="NIFTY option";s.underlyingSymbol="NIFTY";s.underlyingKey="NSE_INDEX|Nifty 50";s.optionKey="NSE_FO|123";s.strategy=AiTrader.SCALP;s.version="local-v5";s.direction="CE";s.family="BREAKOUT";s.created=NOW.minusSeconds(120);s.entry=100;s.premiumStop=90;s.premiumTarget=120;s.quantity=10;s.lots=1;s.underlyingEntry=25000;s.underlyingStop=24990;s.underlyingTarget=25018;s.riskStatus="APPROVED";return s;}
    static ShadowTracker.Shadow closed(double net,int seconds){var s=trade();s.status="CLOSED";s.outcome="Stop";s.asTradedOutcome="Stop";s.asTradedKnown=true;s.asTradedExit=net<0?90:110;s.asTradedPnlInr=net;s.pnlKnown=true;s.actualExitAt=NOW.minusSeconds(seconds);s.closed=s.actualExitAt;s.created=s.closed.minusSeconds(120);s.portfolioAdmitted=true;return s;}
    static void pairs(){
        var rows=List.of(new ContributionReport.Pair("a",1.0,false,false,null),new ContributionReport.Pair("b",-2.0,false,false,null),new ContributionReport.Pair("c",.5,true,false,null),new ContributionReport.Pair("d",-.5,false,true,null),new ContributionReport.Pair("e",null,true,false,null),new ContributionReport.Pair("a",99.0,true,false,null));
        var s=ContributionReport.score("flow","v1",rows);check(s.evaluated()==5&&s.paired()==4&&s.accepted()==1&&s.rejected()==3,"unique and verified pairs");check(s.missedWins()==1&&s.avoidedLosses()==2&&s.unavailable()==1,"missed winners, avoided losses, missing data");near(s.withoutR(),-.25,"baseline per opportunity");near(s.withR(),.125,"filtered per opportunity");near(s.incrementalR(),.375,"incremental");near(s.knownWithoutR(),-1.0/6,"known baseline");near(s.knownWithR(),1.0/6,"known filtered");
        var empty=ContributionReport.score("ml","none",List.of(new ContributionReport.Pair("x",null,null,true,null)));check(empty.withR()==null&&empty.paired()==0&&empty.status().equals("NO_VERIFIED_PAIRS"),"unknown is not a zero-return pair");
        var alternate=ContributionReport.score("exit","v1",List.of(new ContributionReport.Pair("x",-1.0,true,false,.5)));near(alternate.incrementalR(),1.5,"paired exit alternative");
        var f=closed(-100,5);f.strategy=FlowResearch.PAIR;f.configId="one";f.facts=Map.of("pairAccepted",0.0,"pairNoDataStrict",1.0,"pairFlowOk",0.0);var report=ContributionReport.report(List.of(f,f));check(report.size()==1&&report.get(0).paired()==1&&report.get(0).unavailable()==1,"actual flow schema, no double count");
        var bad=closed(-100,5);bad.strategy=FlowResearch.PAIR;bad.configId="two";bad.facts=f.facts;bad.exitStale=true;var cohorts=ContributionReport.report(List.of(f,bad));check(cohorts.size()==2&&cohorts.stream().anyMatch(x->x.paired()==0),"version isolation and stale exclusion");
    }
    static void portfolio(){
        var limits=new RiskLimits(10000,500,2000,5);var c=trade();check(PortfolioStudy.decide(c,List.of(),limits,NOW).admitted(),"in-budget candidate");
        var open=trade();open.portfolioAdmitted=true;check(!PortfolioStudy.decide(c,List.of(open),limits,NOW).admitted(),"correlated position blocks");
        check(!PortfolioStudy.decide(c,List.of(closed(-600,60),closed(-600,120)),limits,NOW).admitted(),"consecutive losses cooldown");
        check(PortfolioStudy.decide(c,List.of(closed(-100,1000),closed(-100,1200)),limits,NOW).admitted(),"expired cooldown");
        check(!PortfolioStudy.decide(c,List.of(closed(-1950,1100)),limits,NOW).admitted(),"remaining budget blocks");
        var count=new ArrayList<ShadowTracker.Shadow>();for(int i=0;i<5;i++)count.add(closed(10,30+i));check(!PortfolioStudy.decide(c,count,limits,NOW).admitted(),"trade limit");
        var unknown=closed(-100,5);unknown.actualExitAt=null;check(!PortfolioStudy.decide(c,List.of(unknown),limits,NOW).admitted(),"unknown portfolio outcome fails closed");
        c.paperLimit=true;check(!PortfolioStudy.decide(c,List.of(),limits,NOW).admitted(),"research-only fill excluded");c.paperLimit=false;
        c.family="RANGE";var stopped=closed(-100,100);stopped.family="RANGE";check(!PortfolioStudy.decide(c,List.of(stopped),limits,NOW).admitted(),"same support proxy rejected");
    }
    static void review(){
        var s=closed(-30,10);s.asTradedExit=100;s.actualUnderlyingExit=25003.0;s.actualExitIv=10.0;s.ivAtEntry=14.0;s.thetaPerMinute=.02;s.actualBestUnderlying=25005.0;s.actualWorstUnderlying=24999.0;s.bestPremiumBid=103.0;s.worstPremiumBid=95.0;
        var r=PostTradeAnalysis.index(s,List.of(s));check(r.findings().stream().anyMatch(x->x.category().equals("Weak option momentum")&&x.confidence().equals("OBSERVED")),"positive index but weak option");check(r.findings().stream().anyMatch(x->x.category().equals("Volatility contraction")),"observed IV drop");near(r.premiumMaeR(),.5,"premium MAE");near(r.underlyingMfeR(),.5,"underlying MFE");
        s.actualExitAt=null;s.exitStale=true;check(PostTradeAnalysis.index(s,List.of(s)).netInr()==null,"stale exit not reported as known");
        var t=new PaperTrade();t.id="Z1";t.name="Zinc Mini";t.strategy="cross";t.side=1;t.openedAt=NOW.minusSeconds(60);t.closedAt=NOW;t.status="CLOSED";t.exitReason="Stop hit";t.netInr=-1160.0;t.riskInr=1110;t.mfeR=.1;t.maeR=1.05;var cr=PostTradeAnalysis.commodity(t);check(cr.findings().stream().anyMatch(x->x.category().equals("Execution cost")),"commodity stop overshoot");t.estimatedExit=true;check(PostTradeAnalysis.commodity(t).netInr()==null,"estimated commodity exit excluded");
    }
    static void persistence(){
        var db=new DriverManagerDataSource("jdbc:h2:mem:agentIntelChecks;DB_CLOSE_DELAY=-1","sa","");var journal=new Journal(new JdbcTemplate(db),new ObjectMapper().findAndRegisterModules());var a=new AgentIntelligence(journal);
        String id=AgentIntelligence.id("NIFTY",NOW);a.record(id,NOW,"NIFTY",AgentIntelligence.SETUP,"BREAKOUT","PASS","score 70",4.0);a.record(id,NOW,"NIFTY",AgentIntelligence.SETUP,"BREAKOUT","PASS","score 71",6.0);a.record(id,NOW,"NIFTY",AgentIntelligence.SETUP,"RANGE","BLOCK","no edge",6.0);a.record(id,NOW,"NIFTY",AgentIntelligence.ML,"","UNAVAILABLE","no model",null);a.flush(NOW);
        var restored=new AgentIntelligence(journal);var m=restored.activity(NOW);check(((Number)m.get("storedEvents")).intValue()==3,"persistence and candidate dedup");check(((List<?>)m.get("recent")).size()==3,"restored evidence");check(((List<?>)restored.activity(NOW.plus(Duration.ofDays(1))).get("recent")).isEmpty(),"IST day boundary");
    }
    static void observer(){var seen=new ArrayList<String>();var d=new HashMap<String,Object>();var old=com.marketai.ai.LocalAgents.scalp(d,true);var observed=com.marketai.ai.LocalAgents.scalp(d,true,com.marketai.ai.LocalRules.NOW,(stage,candidate,verdict,evidence,ms)->seen.add(stage+"|"+verdict));check(old.equals(observed),"observer must not change decision");check(seen.equals(List.of("Strategy candidates|UNAVAILABLE")),"missing indicator evidence");}
    public static void runAll(){pairs();portfolio();review();persistence();observer();}
    public static void main(String[] args){runAll();System.out.println("PASS: matched opportunities, risk study, post-trade evidence, H2 persistence and deduplication");}
}
