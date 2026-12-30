package com.marketai.crew;

import com.marketai.audit.Candles;
import com.marketai.phase4.Journal;
import org.springframework.stereotype.Service;
import org.slf4j.LoggerFactory;
import java.time.*;
import java.util.*;

/** Observational ledger. Never authorizes orders or alters an entry/exit threshold. */
@Service
public class AgentIntelligence {
    public static final String DATA="Data quality", REGIME="Market regime", SETUP="Strategy candidates", HISTORY="Performance context",
            OPTION="Option execution analysis", ML="ML estimate", RISK="Portfolio risk", FINAL="Final validation", EXIT="Exit management", LEARN="Post-trade analysis";
    public static final String FLOW="Order-flow confirmation (paired)";
    public static final List<String> STAGES=List.of(DATA,REGIME,SETUP,HISTORY,OPTION,FLOW,ML,RISK,FINAL,EXIT,LEARN);
    public record Event(String id, Instant at, String symbol, String stage, String candidate, String verdict, String evidence, Double latencyMs) {}
    public record Saved(List<Event> events) {}
    private static final String KEY="own-agent-intelligence-v1";
    private static final int KEEP=50000, DAYS=30;
    private final Journal journal;
    private final LinkedHashMap<String,Event> events=new LinkedHashMap<>();
    private boolean dirty; private String storageError; private Instant lastSave;
    public AgentIntelligence(Journal journal){this.journal=journal;try{journal.load(KEY,Saved.class).ifPresent(s->{if(s.events()!=null)for(var e:s.events())events.put(key(e),e);});}catch(RuntimeException e){storageError="Cannot restore agent ledger";LoggerFactory.getLogger(getClass()).warn(storageError,e);}}
    private static String key(Event e){return e.id()+"|"+e.stage()+"|"+e.candidate();}
    public static String id(String symbol,Instant at){return symbol+"@"+at;}
    public synchronized void record(String id,Instant at,String symbol,String stage,String candidate,String verdict,String evidence,Double latencyMs){
        if(id==null||at==null||!STAGES.contains(stage))return;
        var e=new Event(id,at,symbol,stage,candidate==null?"":candidate,verdict,evidence==null?"":evidence.substring(0,Math.min(650,evidence.length())),latencyMs!=null&&Double.isFinite(latencyMs)&&latencyMs>=0?latencyMs:null);
        // One outcome per look/stage/candidate. No double count on retries of ranking calls.
        events.put(key(e),e);dirty=true;
        while(events.size()>KEEP)events.remove(events.keySet().iterator().next());
    }
    public synchronized void flush(Instant now){
        if(!dirty)return;
        if(lastSave!=null&&Duration.between(lastSave,now).toSeconds()<60)return;
        events.values().removeIf(e->e.at().isBefore(now.minus(Duration.ofDays(DAYS))));
        try{journal.save(KEY,new Saved(List.copyOf(events.values())));dirty=false;storageError=null;lastSave=now;}catch(RuntimeException e){storageError="Agent ledger save failed";lastSave=now;LoggerFactory.getLogger(getClass()).warn(storageError,e);}
    }
    public synchronized Map<String,Object> activity(Instant now){
        var day=Candles.day(now);var today=events.values().stream().filter(e->Candles.day(e.at()).equals(day)).toList();
        var rows=new ArrayList<Map<String,Object>>();
        for(String stage:STAGES){var l=today.stream().filter(e->stage.equals(e.stage())).toList();var m=new LinkedHashMap<String,Object>();m.put("stage",stage);m.put("evaluated",l.size());m.put("uniqueLooks",l.stream().map(Event::id).distinct().count());m.put("accepted",count(l,"PASS"));m.put("rejected",count(l,"BLOCK"));m.put("waiting",count(l,"WAIT"));m.put("unavailable",count(l,"UNAVAILABLE"));m.put("observed",count(l,"INFO"));m.put("unavailablePct",l.isEmpty()?null:100.0*count(l,"UNAVAILABLE")/l.size());m.put("latencyMs",l.stream().filter(e->e.latencyMs()!=null).mapToDouble(Event::latencyMs).average().stream().boxed().findFirst().orElse(null));m.put("last",l.stream().max(Comparator.comparing(Event::at)).orElse(null));rows.add(m);}
        var m=new LinkedHashMap<String,Object>();m.put("day",day.toString());m.put("stages",rows);m.put("recent",today.stream().sorted(Comparator.comparing(Event::at).reversed()).limit(80).toList());m.put("storageError",storageError);m.put("retentionDays",DAYS);m.put("maxEvents",KEEP);m.put("storedEvents",events.size());return m;
    }
    private static long count(List<Event> l,String verdict){return l.stream().filter(e->verdict.equals(e.verdict())).count();}
}
