package com.marketai.commodity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.phase4.Journal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.time.*;
import java.util.*;

/** Executable without Maven as well as through JUnit. No broker calls or real orders. */
public final class CommodityIntelligenceChecks {
    private static final Instant NOW=Instant.parse("2026-12-30T10:00:00Z");
    private static final CommoditySpec Z=CommoditySpec.of("ZINC"), G=CommoditySpec.of("GOLD"), N=CommoditySpec.of("NATGAS");
    static void check(boolean b,String what){if(!b)throw new AssertionError(what);}
    static boolean yes(CommodityPortfolio.Admission a,String name){return a.checks().stream().filter(c->name.equals(c.name())).findFirst().orElseThrow().passed();}
    static PaperTrade open(String id,CommoditySpec s,int side,Instant at){var t=new PaperTrade();t.id=id;t.commodity=s.id();t.name=s.name();t.contractKey=s.id()+"-JAN";t.side=side;t.openedAt=at;t.signalAt=at.minusSeconds(5);t.signalOrigin=at.minusSeconds(120);t.entry=s==Z?365:s==G?120000:260;t.last=t.entry;t.perPoint=s.perPoint();t.risk=1000/s.perPoint();t.initialStop=t.stop=t.entry-side*t.risk;t.target=t.entry+side*2*t.risk;t.riskInr=1100;t.marginInr=40000;t.portfolioMarkAt=at;t.strategy="cross";t.version=Plan.VERSION;t.configId=Plan.base(Family.EMA50_CROSS,side,5,2);t.signalKey=t.configId+"|"+t.contractKey+"|"+t.signalOrigin;t.regime="TREND_UP";return t;}
    static PaperTrade closed(String id,CommoditySpec s,int side,Instant at,double pnl){var t=open(id,s,side,at.minusSeconds(120));t.closedAt=at;t.status="CLOSED";t.exitQuality="VERIFIED";t.netInr=pnl;t.grossInr=pnl+100;t.costsInr=100.0;t.netR=pnl/t.riskInr;t.exitReason=pnl<0?"Stop hit":"Target reached";return t;}
    static CommodityPortfolio.Admission admit(CommodityConfig k,List<PaperTrade> all,CommoditySpec s,int side,Instant origin,double stop,double risk,Double margin,Instant now){return CommodityPortfolio.check(k,all,s,s.id()+"-JAN",side,origin,s==Z?365:s==G?120000:260,stop,1,risk,margin,now);}
    static void risk(){var k=new CommodityConfig();k.dailyLoss=2000;k.portfolioOpenRisk=2000;k.portfolioCapital=200000;k.portfolioMaxDrawdown=6000;
        check(admit(k,List.of(),Z,1,NOW.minusSeconds(60),364,1000,50000.0,NOW).checks().stream().allMatch(Check::passed),"eligible new position");
        var o=open("a",Z,1,NOW.minusSeconds(5));var p=CommodityPortfolio.snapshot(k,List.of(o),NOW);check(p.reservedRisk()>1000&&p.dailyLeft()<1000,"reserve open stop and charges");
        var a=admit(k,List.of(o),G,1,NOW.minusSeconds(60),119900,1000,40000.0,NOW);check(!yes(a,"Portfolio correlated exposure")&&!yes(a,"Portfolio daily risk")&&!yes(a,"Portfolio aggregate risk"),"aggregate and correlated cap");
        o.last=360;check(CommodityPortfolio.snapshot(k,List.of(o),NOW).reservedRisk()>5000,"mark beyond stop reserves worse loss");o.last=365;o.portfolioMarkAt=NOW.minusSeconds(20);check(!yes(admit(k,List.of(o),N,1,NOW,259,500,40000.0,NOW),"Portfolio data"),"stale mark fails closed");
        var loss=closed("loss",Z,1,NOW.minusSeconds(600),-1600);check(!yes(admit(k,List.of(loss),N,1,NOW,259,500,40000.0,NOW),"Portfolio daily risk"),"remaining daily budget");loss.estimatedExit=true;check(!yes(admit(k,List.of(loss),N,1,NOW,259,100,40000.0,NOW),"Portfolio data"),"unknown exit fails closed");
        var missing=admit(k,List.of(),G,1,NOW,119900,1000,null,NOW);check(!yes(missing,"Portfolio capital and margin")&&missing.marginSource().equals("FULL_NOTIONAL_FALLBACK"),"missing margin reserves notional");
        k.portfolioMaxDrawdown=500;check(!yes(admit(k,List.of(),N,1,NOW,259,1000,40000.0,NOW),"Portfolio drawdown"),"drawdown limit includes new risk");
    }
    static void cooldown(){var k=new CommodityConfig();k.portfolioCapital=1e6;k.dailyLoss=10000;k.portfolioOpenRisk=10000;
        var a=closed("a",Z,1,NOW.minusSeconds(1800),-500);var b=closed("b",Z,1,NOW.minusSeconds(300),-500);var history=List.of(a,b);
        check(!yes(admit(k,history,Z,1,NOW,362,1000,50000.0,NOW),"Portfolio consecutive loss pause"),"two losses block");
        check(yes(admit(k,history,Z,-1,NOW,366,1000,50000.0,NOW),"Portfolio consecutive loss pause"),"opposite side not automatically blocked by streak; original day rules remain");
        var later=NOW.plusSeconds(1800);check(yes(admit(k,history,Z,1,later,362,1000,50000.0,later),"Portfolio consecutive loss pause"),"cooldown expires");
        check(!yes(admit(k,history,Z,1,later,b.initialStop,1000,50000.0,later),"Portfolio fresh setup"),"same stop zone invalidated");
        check(!yes(admit(k,history,Z,1,b.openedAt,362,1000,50000.0,later),"Portfolio fresh setup"),"old cross invalidated");
        check(yes(admit(k,history,Z,1,later,362,1000,50000.0,later),"Portfolio fresh setup"),"new cross and zone");
        var win=closed("win",Z,1,NOW.minusSeconds(60),100);check(yes(admit(k,List.of(a,b,win),Z,1,NOW,362,1000,50000.0,NOW),"Portfolio consecutive loss pause"),"winning closure resets streak");
    }
    static void depth(){var k=new CommodityConfig();var u=new Depth.Unit(1000);var d=new Depth(List.of(new Depth.Level(364.95,3)),List.of(new Depth.Level(365.05,3)));u.see(d);
        var q=new CommodityBroker.Quote(365,364.95,365.05,10,10,NOW,NOW,3,3,d);
        check(CommodityPortfolio.fill(Z,k,1,q,u,NOW).price()!=null,"valid depth");check(CommodityPortfolio.fill(Z,k,1,q,u,NOW.plusSeconds(5)).price()==null,"quote age limit");check(CommodityPortfolio.fill(Z,k,1,q,new Depth.Unit(1000),NOW).price()==null,"unknown depth units");
        var wrong=new CommodityBroker.Quote(365,364.95,365.10,10,10,NOW,NOW,3,3,d);check(CommodityPortfolio.fill(Z,k,1,wrong,u,NOW).price()==null,"quote-depth mismatch");
        var empty=new CommodityBroker.Quote(365,364.95,365.05,10,10,NOW,NOW,3,3,null);check(CommodityPortfolio.fill(Z,k,1,empty,u,NOW).price()==null,"no depth");
    }
    static void contributions(){var k=new CommodityConfig();var c=new LabConfig();var a=closed("a",Z,1,NOW.minusSeconds(300),1100);var b=closed("b",Z,1,NOW.minusSeconds(600),-1100);var missing=closed("m",Z,1,NOW.minusSeconds(900),-1100);var bad=closed("bad",Z,1,NOW.minusSeconds(1200),1100);bad.estimatedExit=true;
        a.facts=Map.of("vwapDistance",1.0);b.facts=Map.of("vwapDistance",-1.0);missing.facts=Map.of();bad.facts=Map.of("vwapDistance",1.0);
        var exit=closed("exit",Z,1,NOW.minusSeconds(300),2200);exit.configId=a.configId+"+hold=30";exit.signalKey=exit.configId+"|"+exit.contractKey+"|"+exit.signalOrigin;
        var r=CommodityContribution.report(List.of(a,a,b,missing,bad,exit),k,c);
        var v=r.stream().filter(x->x.score().agent().startsWith("VWAP")).findFirst().orElseThrow();check(v.score().evaluated()==4&&v.score().paired()==3&&v.unknownOutcome()==1&&v.score().unavailable()==2,"deduplicated verified outcomes, missing vs unknown");check(v.score().avoidedLosses()==2&&Math.abs(v.score().incrementalR()-2.0/3)<1e-9,"full-policy explicit missing-data skip");check(Math.abs(v.score().knownWithR()-.5)<1e-9,"known-only expectancy");
        var e=r.stream().filter(x->x.method().equals("MATCHED_EXIT_VARIANT")).findFirst().orElseThrow();check(e.score().paired()==1&&Math.abs(e.score().incrementalR()-1)<1e-9,"matched exit gain");exit.entry+=.05;check(CommodityContribution.report(List.of(a,exit),k,c).stream().filter(x->x.method().equals("MATCHED_EXIT_VARIANT")).findFirst().orElseThrow().score().paired()==0,"nonidentical fill excluded");
    }
    static void adaptive(){var c=new LabConfig();c.mlTrades=10;c.mlDays=10;var all=new ArrayList<PaperTrade>();
        for(int d=10;d>=1;d--){var at=NOW.minus(Duration.ofDays(d));var a=closed("a"+d,Z,1,at,1100);all.add(a);var b=closed("b"+d,Z,1,at,d>3?100:20000);b.configId=Plan.base(Family.EMA9_21,1,5,2);b.signalKey=b.configId+"|"+b.signalOrigin;all.add(b);}
        // Today's exceptional outcome is not available at the daily selection cutoff.
        var today=closed("today",Z,1,NOW.minusSeconds(30),999999);today.configId=Plan.base(Family.EMA9_21,1,5,2);all.add(today);
        var f=CommodityAdaptive.choose(all,NOW,c,Set.of());var candidate=f.candidates().get(0);check(candidate.configId().equals(Plan.base(Family.EMA50_CROSS,1,5,2)),"select earlier period, not best later result");check(candidate.status().equals("PAPER_CANDIDATE_ONLY"),"both partitions meet gates");
        var post=closed("post",Z,1,NOW.plusSeconds(240),1100);all.add(post);check(((Number)CommodityAdaptive.forward(f,all).get(0).get("observed")).intValue()==1,"forward only after recommendation");
        var disabled=CommodityAdaptive.choose(all,NOW,c,Set.of(candidate.configId()));check(disabled.candidates().stream().noneMatch(x->Objects.equals(candidate.configId(),x.configId())),"disabled config cannot be selected");
        check(CommodityAdaptive.choose(List.of(today),NOW,c,Set.of()).candidates().isEmpty(),"no same-day leakage");
        var db=new DriverManagerDataSource("jdbc:h2:mem:commodityIntel;DB_CLOSE_DELAY=-1","sa","");var journal=new Journal(new JdbcTemplate(db),new ObjectMapper().findAndRegisterModules());journal.save("frozen",f);check(journal.load("frozen",CommodityAdaptive.Frozen.class).orElseThrow().equals(f),"frozen recommendation persistence");
        var state=new CommodityDesk.State();state.trades.add(closed("persist",Z,1,NOW.minusSeconds(300),-500));journal.save("desk",state);var restored=journal.load("desk",CommodityDesk.State.class).orElseThrow();check(CommodityPortfolio.snapshot(new CommodityConfig(),restored.trades,NOW).realizedToday()==-500,"persisted daily risk restored");
    }
    static void deskAdmission(){
        var k=new CommodityConfig();k.globalWindow="off";k.maxCostShare=.6;k.dailyLoss=1800;k.portfolioOpenRisk=1800;k.portfolioCapital=2e6;k.portfolioMaxDrawdown=10000;
        var db=new DriverManagerDataSource("jdbc:h2:mem:commodityDeskIntel;DB_CLOSE_DELAY=-1","sa","");
        var journal=new Journal(new JdbcTemplate(db),new ObjectMapper().findAndRegisterModules());
        var desk=new CommodityDesk(k,new CommodityData(null,null,null),new InventoryWatch(k,u->""),new PaperBroker(k),new com.marketai.notice.Notices(journal),null,journal,Clock.fixed(NOW,ZoneOffset.UTC));desk.catchUp(NOW);
        var day=NOW.atZone(MarketHours.IST).toLocalDate();desk.hours(new MarketHours.Day(day,day.atTime(9,0).atZone(MarketHours.IST).toInstant(),day.atTime(23,55).atZone(MarketHours.IST).toInstant(),true,"test"));
        var a=desk.live("ZINC");var b=desk.live("GOLD");prepare(desk,a,Z,365,1,1000);prepare(desk,b,G,120000,100,1);
        var d1=new EmaFibStrategy.Decision(EmaFibStrategy.State.READY,1,NOW.minusSeconds(300),NOW.minusSeconds(900),365,364,368,1,null,List.of(Check.of("Signal",true,"test")),"test");
        var d2=new EmaFibStrategy.Decision(EmaFibStrategy.State.READY,1,NOW.minusSeconds(300),NOW.minusSeconds(900),120000,119900,120300,100,null,List.of(Check.of("Signal",true,"test")),"test");
        var failures=new java.util.concurrent.ConcurrentLinkedQueue<Throwable>();var start=new java.util.concurrent.CountDownLatch(1);
        Runnable one=()->{try{start.await();invoke(desk,Z,a,d1);}catch(Throwable e){failures.add(e);}};Runnable two=()->{try{start.await();invoke(desk,G,b,d2);}catch(Throwable e){failures.add(e);}};
        var t1=Thread.ofPlatform().start(one);var t2=Thread.ofPlatform().start(two);start.countDown();try{t1.join();t2.join();}catch(InterruptedException e){throw new AssertionError(e);}
        check(failures.isEmpty(),"concurrent admission failures: "+failures);check(desk.state().trades.size()==1,"concurrent admissions cannot reserve two correlated positions");
        var saved=journal.load("commodity-desk-v1",CommodityDesk.State.class).orElseThrow();check(saved.trades.size()==1&&saved.trades.get(0).portfolioVersion.equals(CommodityPortfolio.VERSION),"durable admission before second candidate");
        check(!desk.state().refusals.isEmpty(),"other candidate logged as rejected");
        var failing=new Journal(new JdbcTemplate(db),new ObjectMapper().findAndRegisterModules()){
            @Override public <T> Optional<T> load(String key,Class<T> type){return Optional.empty();}
            @Override public void save(String key,Object value){throw new IllegalStateException("simulated write failure");}
        };
        var failDesk=new CommodityDesk(k,new CommodityData(null,null,null),new InventoryWatch(k,u->""),new PaperBroker(k),new com.marketai.notice.Notices(journal),null,failing,Clock.fixed(NOW,ZoneOffset.UTC));failDesk.catchUp(NOW);failDesk.hours(desk.hours());var f=failDesk.live("ZINC");prepare(failDesk,f,Z,365,1,1000);try{invoke(failDesk,Z,f,d1);}catch(Exception e){throw new AssertionError(e);}
        check(failDesk.state().trades.isEmpty()&&Boolean.TRUE.equals(failDesk.portfolio(NOW).get("storageBlocked")),"failed persistence rolls back reservation and blocks entry");
    }
    static void prepare(CommodityDesk desk,CommodityDesk.Live l,CommoditySpec spec,double px,double atr,double lot){
        l.contract=new CommodityData.Contract(spec.id(),spec.id()+"-JAN",spec.name(),NOW.atZone(MarketHours.IST).toLocalDate().plusDays(20),lot,1,null,spec.tick());
        var bars=new ArrayList<com.marketai.audit.Ohlcv>();for(int i=70;i>=1;i--)bars.add(new com.marketai.audit.Ohlcv(NOW.minusSeconds(300L*i),px,px+atr*.5,px-atr*.5,px,100,100));l.bars=bars;l.series=new Series(bars,50);l.last=bars.size()-1;l.looked=bars.get(bars.size()-1).time();
        var depth=new Depth(List.of(new Depth.Level(px-spec.tick(),3)),List.of(new Depth.Level(px+spec.tick(),3)));l.quote=new CommodityBroker.Quote(px,px-spec.tick(),px+spec.tick(),100,100,NOW,NOW,3,3,depth);l.marginBuy=l.marginSell=50000.0;l.marginAt=NOW;l.gates=desk.gates(spec,l,NOW);
    }
    static void invoke(CommodityDesk desk,CommoditySpec spec,CommodityDesk.Live l,EmaFibStrategy.Decision d)throws Exception{var m=CommodityDesk.class.getDeclaredMethod("act",CommoditySpec.class,CommodityDesk.Live.class,EmaFibStrategy.Decision.class,Instant.class);m.setAccessible(true);m.invoke(desk,spec,l,d,NOW);}
    public static void runAll(){risk();cooldown();depth();contributions();adaptive();deskAdmission();}
    public static void main(String[] args){runAll();System.out.println("PASS: commodity portfolio, cooldown, depth, matched contribution, chronological adaptive research and H2 persistence");}
}
