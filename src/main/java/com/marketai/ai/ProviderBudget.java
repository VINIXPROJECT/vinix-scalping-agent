package com.marketai.ai;

import com.marketai.phase4.Journal;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import java.time.*;
import java.util.*;

/** Durable, atomic attempt cap and point-in-time opportunity deduplication for the two main desks. */
@Service
public class ProviderBudget {
    public record Usage(int attempts,int successes,int failures,long inputTokens,long outputTokens,long elapsedMs,int missingUsage) {
        Usage reserve(){return new Usage(attempts+1,successes,failures,inputTokens,outputTokens,elapsedMs,missingUsage);}
        Usage finish(boolean ok,long in,long out,long ms){return new Usage(attempts,successes+(ok?1:0),failures+(ok?0:1),inputTokens+Math.max(0,in),outputTokens+Math.max(0,out),elapsedMs+ms,missingUsage+(in<0||out<0?1:0));}
    }
    // Extra fields are optional for v1 journals. Never discard old attempt counters on migration.
    public record Day(String date,Map<String,Usage> markets,Map<String,Usage> models,Set<String> opportunities) {
        public Day { markets=markets==null?Map.of():Map.copyOf(markets);models=models==null?Map.of():Map.copyOf(models);opportunities=opportunities==null?Set.of():Set.copyOf(opportunities); }
    }
    public record Ticket(String date,String market,String model) {}
    private static final String KEY="provider-budget-v1";
    private static final Usage ZERO=new Usage(0,0,0,0,0,0,0);
    private final Journal journal; private final int index,commodity,overall; private Day day;
    private String problem;
    @Value("${ai.provider-budget.model-prices:}") private String modelPrices="";
    public ProviderBudget(Journal journal,@Value("${ai.provider-budget.index-calls:30}") int index,@Value("${ai.provider-budget.commodity-calls:30}") int commodity,@Value("${ai.provider-budget.total-calls:60}") int overall){
        this.journal=journal;this.index=Math.max(0,index);this.commodity=Math.max(0,commodity);this.overall=Math.max(0,overall);
        try{day=journal.load(KEY,Day.class).orElse(null);}catch(RuntimeException e){problem="Cannot restore API usage; remote trading blocked";}
    }
    private String today(){return LocalDate.now(ZoneId.of("Asia/Kolkata")).toString();}
    private void roll(){if(day==null||!today().equals(day.date()))day=new Day(today(),Map.of(),Map.of(),Set.of());}
    private void commit(Day d){try{journal.save(KEY,d);day=d;}catch(RuntimeException e){problem="Cannot persist API usage; remote trading blocked";throw e;}}
    public synchronized Ticket reserve(String market){return reserve(market,UUID.randomUUID().toString(),"unknown");} // offline compatibility
    public synchronized Ticket reserve(String market,String opportunity,String model){
        roll();if(problem!=null)throw new IllegalStateException(problem);
        if(!Set.of("index","commodity").contains(market)||opportunity==null||opportunity.isBlank()||model==null||model.isBlank())throw new IllegalArgumentException("Missing main paper request identity");
        String id=market+"|"+opportunity;
        if(day.opportunities().contains(id))throw new IllegalStateException("Opportunity already requested");
        var u=day.markets().getOrDefault(market,ZERO);int used=day.markets().values().stream().mapToInt(Usage::attempts).sum();
        if(u.attempts()>=(market.equals("index")?index:commodity)||used>=overall)throw new IllegalStateException("Daily API attempt allowance exhausted: "+market);
        var m=new HashMap<>(day.markets());m.put(market,u.reserve());var models=new HashMap<>(day.models());String key=market+"|"+model;models.put(key,models.getOrDefault(key,ZERO).reserve());var ids=new HashSet<>(day.opportunities());ids.add(id);
        commit(new Day(day.date(),m,models,ids));return new Ticket(day.date(),market,model);
    }
    public synchronized void finish(Ticket t,boolean ok,long input,long output,long ms){
        if(t==null)return;roll();if(!day.date().equals(t.date()))return;var m=new HashMap<>(day.markets());var models=new HashMap<>(day.models());String key=t.market()+"|"+t.model();
        long in=input,out=output,elapsed=Math.max(0,ms);m.put(t.market(),m.getOrDefault(t.market(),ZERO).finish(ok,in,out,elapsed));models.put(key,models.getOrDefault(key,ZERO).finish(ok,in,out,elapsed));commit(new Day(day.date(),m,models,day.opportunities()));
    }
    /** Configured USD / million tokens, by actual requested model. Unknown rates never become free calls. */
    static Map<String,double[]> prices(String text){var out=new HashMap<String,double[]>();if(text==null)return out;for(String item:text.split(";")){try{var a=item.trim().split("=",2);var b=a[1].split(":",2);double x=Double.parseDouble(b[0]),y=Double.parseDouble(b[1]);if(!a[0].isBlank()&&Double.isFinite(x)&&Double.isFinite(y)&&x>=0&&y>=0)out.put(a[0].trim(),new double[]{x,y});}catch(RuntimeException ignored){}}return out;}
    public synchronized Map<String,Object> view(){
        roll();var m=new LinkedHashMap<String,Object>();m.put("date",day.date());m.put("index",day.markets().getOrDefault("index",ZERO));m.put("commodity",day.markets().getOrDefault("commodity",ZERO));m.put("indexLimit",index);m.put("commodityLimit",commodity);m.put("totalLimit",overall);m.put("problem",problem);m.put("models",day.models());
        var rates=prices(modelPrices);double cost=0;boolean complete=true;int tracked=0;var marketCosts=new LinkedHashMap<String,Double>();for(String market:List.of("index","commodity")){double subtotal=0;boolean known=true;int seen=0;for(var e:day.models().entrySet()){if(!e.getKey().startsWith(market+"|"))continue;var u=e.getValue();seen+=u.attempts();var rate=rates.get(e.getKey().substring(market.length()+1));if(rate==null||u.failures()>0||u.missingUsage()>0||u.attempts()!=u.successes()+u.failures())known=false;if(rate!=null)subtotal+=(u.inputTokens()*rate[0]+u.outputTokens()*rate[1])/1_000_000d;}if(seen!=day.markets().getOrDefault(market,ZERO).attempts())known=false;marketCosts.put(market,known?subtotal:null);tracked+=seen;cost+=subtotal;complete&=known;}
        m.put("estimatedUsd",complete?cost:null);m.put("estimatedUsdByMarket",marketCosts);m.put("knownTokenCostUsd",cost);m.put("costStatus",complete?"Estimated standard token cost; not invoice, cache or tax inclusive":"Incomplete pricing or token usage; actual billed cost unavailable");return m;
    }
}
