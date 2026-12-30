package com.marketai.commodity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.ai.*;
import com.marketai.audit.Ohlcv;
import com.marketai.phase4.Journal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

/** Offline executable regression checks. No broker, Claude key or paid HTTP calls. */
public final class ProviderIntegrationChecks {
    private static int checks;
    static void check(boolean b,String why){if(!b)throw new AssertionError(why);checks++;}
    static void rejects(Runnable f,String why){try{f.run();}catch(RuntimeException e){checks++;return;}throw new AssertionError(why);}
    public static void main(String[] args) throws Exception {
        checks=0;var mapper=new ObjectMapper().findAndRegisterModules();
        var ds=new DriverManagerDataSource("jdbc:h2:mem:providers-"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1","sa","");
        var journal=new Journal(new JdbcTemplate(ds),mapper);var budget=new ProviderBudget(journal,2,2,3);
        var ai=new AiTrader("LOCAL","","test","fake-key","test-model",20,mapper,journal);
        var commodity=new CommodityProviderState(journal,budget,mapper,"fake-key","test-model","LOCAL");
        ai.setMode(AiTrader.Mode.OFF);
        for(String a:List.of("OWN","CLAUDE"))for(String b:List.of("OWN","CLAUDE")){
            ai.setBrain(a);long gen=ai.brainChanges();commodity.set(b);
            check(ai.brain().equals(a)&&commodity.selection().mode().name().equals(b)&&ai.brainChanges()==gen&&ai.mode()==AiTrader.Mode.OFF,"independent switches / OFF");
        }
        rejects(()->ai.setBrain("HYBRID"),"index hybrid rejected");rejects(()->commodity.set("HYBRID"),"commodity hybrid rejected");rejects(()->ai.setMode(AiTrader.Mode.LIVE),"live rejected");
        var old=commodity.selection();commodity.set("OWN");commodity.set("CLAUDE");check(!commodity.current(old),"old generation rejected");
        ai.setBrain("OWN");check(commodity.selection().mode()==CommodityProviderState.Mode.CLAUDE,"index must not change commodity");
        var scalp=new ScalpAi(ai);Instant now=Instant.parse("2026-12-30T09:20:00Z");for(int i=0;i<61;i++)scalp.recordCall("NIFTY",now);
        ai.setBrain("CLAUDE");check(scalp.mayCall("NIFTY",now,925,true,false),"free calls cannot consume Claude allowance");
        check(new AiTrader("LOCAL","","test","fake-key","test-model",20,mapper,journal).brain().equals("CLAUDE"),"index persistence");
        check(new CommodityProviderState(journal,budget,mapper,"fake-key","test-model","LOCAL").selection().equals(commodity.selection()),"commodity persistence");
        check(new AiTrader("LOCAL","","test","","test-model",20,mapper,journal).mode()==AiTrader.Mode.OFF,"missing key fails closed");
        check(!CommodityDecisionProvider.of(CommodityProviderState.Mode.HYBRID).remoteResearch()&&!CommodityDecisionProvider.of(CommodityProviderState.Mode.CLAUDE).localMain(),"routing");
        var pool=Executors.newFixedThreadPool(8);try{var fs=new ArrayList<Future<Boolean>>();for(int i=0;i<8;i++){final String m=i%2==0?"index":"commodity";fs.add(pool.submit(()->{try{var t=budget.reserve(m);budget.finish(t,true,3,2,10);return true;}catch(IllegalStateException e){return false;}}));}int n=0;for(var f:fs)if(f.get())n++;check(n==3,"atomic shared cap");}finally{pool.shutdownNow();}
        var restored=new ProviderBudget(journal,2,2,3);rejects(()->restored.reserve("index"),"restart may not reset paid budget");
        var bds=new DriverManagerDataSource("jdbc:h2:mem:paper-caps-"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1","sa","");
        var bj=new Journal(new JdbcTemplate(bds),mapper);var priced=new ProviderBudget(bj,30,30,60);
        var rates=ProviderBudget.class.getDeclaredField("modelPrices");rates.setAccessible(true);rates.set(priced,"fixture=3:15");
        var ticket=priced.reserve("index","NIFTY|candle-1","fixture");priced.finish(ticket,true,1000,200,10);
        check(Math.abs((double)priced.view().get("estimatedUsd")-.006)<1e-9,"configurable token cost");
        rejects(()->priced.reserve("index","NIFTY|candle-1","fixture"),"same opportunity cannot be billed twice");
        var persisted=new ProviderBudget(bj,30,30,60);rejects(()->persisted.reserve("index","NIFTY|candle-1","fixture"),"duplicate reservation survives restart");
        var missing=priced.reserve("commodity","ZINC|candle-1","fixture");priced.finish(missing,true,-1,-1,10);check(priced.view().get("estimatedUsd")==null,"missing usage is not zero cost");
        check(ai.compareScalp("disabled",Map.of())==null&&ai.commodityDecision(Map.of())==null,"legacy paid comparison and approval disabled");
        var zones=new ArrayList<Ohlcv>();Instant z=Instant.parse("2026-12-30T04:00:00Z");for(int n=0;n<14;n++)zones.add(new Ohlcv(z.plusSeconds(n*60L),100,100.5,99.5,100,1,0));
        zones.add(new Ohlcv(z.plusSeconds(14*60),100.2,100.5,99.5,99.8,1,0));zones.add(new Ohlcv(z.plusSeconds(15*60),99.8,102,99.7,101.6,1,0));
        check(com.marketai.strategy.OrderBlockContext.detect(zones,z.plusSeconds(15*60),100,1).isEmpty(),"unfinished confirmation excluded");
        check(!com.marketai.strategy.OrderBlockContext.detect(zones,z.plusSeconds(16*60),100.8,1).isEmpty(),"confirmed order block found");
        var missingBar=new ArrayList<>(zones);missingBar.remove(4);check(com.marketai.strategy.OrderBlockContext.detect(missingBar,z.plusSeconds(16*60),100.8,1).isEmpty(),"order block cannot bridge missing candles");
        zones.add(new Ohlcv(z.plusSeconds(16*60),101.6,102,98.8,99,1,0));check(com.marketai.strategy.OrderBlockContext.detect(zones,z.plusSeconds(17*60),99,1).stream().noneMatch(x->x.bullish()),"invalidated demand zone removed");
        var bars=new ArrayList<Ohlcv>();Instant start=Instant.parse("2026-12-30T03:30:00Z");for(int i=0;i<100;i++){double p=100+i*.05;bars.add(new Ohlcv(start.plusSeconds(300L*i),p,p+.4,p-.4,p+.1,100,1000));}
        var t=new Tech(bars,5,30);int i=t.n-1;var spec=CommoditySpec.of("ZINC");var scene=new LabRules.Scene(spec,t,null,i,Regime.TREND_UP,null,10,"NONE");
        for(int side:new int[]{1,-1}){
            var p=Plan.parse(Plan.base(Family.SR_BREAKOUT,side,5,3));double entry=105,stop=entry-side,target=entry+3*side;var u=new Family.Setup(Family.SR_BREAKOUT,side,i,bars.get(i).time(),entry,stop,"test",List.of());
            var candidate=new CommodityMarketContext.Candidate(p,u,scene,entry,stop,target,List.of());
            var j=mapper.createObjectNode();j.put("decision",side==1?"BUY":"SELL");j.put("strategy",p.id());j.put("regime","test");j.put("reason","fixture");j.put("entryLow",entry-.05);j.put("entryHigh",entry+.05);j.put("stop",stop);j.put("target",target);j.put("confidence",.75);j.put("expires",now.plusSeconds(30).toString());for(String a:List.of("bullish","bearish","missing"))j.putArray(a);
            var options=List.of(candidate);check(CommodityDecision.parse(j,options,now,now.plusSeconds(45)).strategy().equals(p.id()),"non-EMA candidate accepted");
            j.put("confidence",1.7);rejects(()->CommodityDecision.parse(j,options,now,now.plusSeconds(45)),"bad confidence");j.put("confidence",.75);
            j.put("strategy","invented");rejects(()->CommodityDecision.parse(j,options,now,now.plusSeconds(45)),"invented strategy");j.put("strategy",p.id());
            j.put("stop",stop+1);rejects(()->CommodityDecision.parse(j,options,now,now.plusSeconds(45)),"changed stop");j.put("stop",stop);
            rejects(()->CommodityDecision.parse(j,options,now.plusSeconds(60),now.plusSeconds(45)),"late response");
        }
        var time=start.plusSeconds(3600);check(CommodityMarketContext.aggregate(bars,5,60,time).size()==1,"completed higher timeframe");var gap=new ArrayList<>(bars);gap.remove(2);check(CommodityMarketContext.aggregate(gap,5,60,time).isEmpty(),"missing constituent");
        System.out.println("Provider integration checks passed: "+checks);
    }
}
