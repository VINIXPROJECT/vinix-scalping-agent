package com.marketai.commodity;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;

/** Bounded async requests, attributed at dispatch. Results are never orders. Desk lock owns admission. */
final class CommodityRemote {
    static final String VERSION="claude-commodity-v1";
    static final class Request {
        final CommodityProviderState.Selection selection; final CommodityMarketContext context; final List<CommodityMarketContext.Candidate> candidates; final Instant deadline;
        final Set<String> invalidCandidates=ConcurrentHashMap.newKeySet(); volatile CommodityDecision answer; volatile String status="PENDING",reason="Awaiting Claude"; volatile Instant received; volatile boolean invalid,handled; Future<?> future;
        Request(CommodityProviderState.Selection s,CommodityMarketContext c,List<CommodityMarketContext.Candidate> options,Instant deadline){selection=s;context=c;candidates=List.copyOf(options);this.deadline=deadline;}
        synchronized void cancel(String why){invalid=true;status="DISCARDED";reason=why;if(future!=null)future.cancel(true);}
        synchronized void complete(CommodityDecision d,Instant at){if(invalid)return;received=at;answer=d;status=d==null?"UNAVAILABLE":d.decision();reason=d==null?"Missing, malformed or expired response":d.reason();}
        Map<String,Object> view(){return CommodityDesk.mapOf("opportunity",context.opportunity(),"commodity",context.commodity(),"contract",context.contract().symbol(),"generation",selection.generation(),"provider",selection.mode(),"asked",context.asOf(),"deadline",deadline,"received",received,"status",status,"reason",reason,"decision",answer,"candidateCount",candidates.size(),"latencyMs",received==null?null:Duration.between(context.asOf(),received).toMillis());}
    }
    private final CommodityProviderState provider; private final Clock clock;
    private final ExecutorService worker=new ThreadPoolExecutor(2,2,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(4),r->{var t=new Thread(r,"commodity-provider");t.setDaemon(true);return t;},new ThreadPoolExecutor.AbortPolicy());
    private final Map<String,Request> requests=new LinkedHashMap<>();
    CommodityRemote(CommodityProviderState provider,Clock clock){this.provider=provider;this.clock=clock;}
    synchronized Request send(CommodityProviderState.Selection s,CommodityMarketContext c,List<CommodityMarketContext.Candidate> options,java.util.function.BooleanSupplier allowed){
        if(s.mode()!=CommodityProviderState.Mode.CLAUDE||options.isEmpty())return null;
        String key=s.generation()+"|"+c.opportunity();if(requests.containsKey(key))return requests.get(key);
        var r=new Request(s,c,options,c.asOf().plusSeconds(45));requests.put(key,r);
        try{r.future=worker.submit(()->{CommodityDecision d=null;try{if(r.invalid||!clock.instant().isBefore(r.deadline)||!allowed.getAsBoolean()){r.cancel("Main paper entry no longer eligible");return;}var j=provider.ask(s,CommodityDecision.PROMPT,CommodityDesk.mapOf("snapshot",c,"deadline",r.deadline),r.deadline,c.opportunity());d=CommodityDecision.parse(j,options,clock.instant(),r.deadline);}catch(RuntimeException ignored){}r.complete(d,clock.instant());});}catch(RejectedExecutionException e){r.cancel("Request queue full");}
        while(requests.size()>200){var first=requests.entrySet().iterator().next();first.getValue().cancel("Retention limit");requests.remove(first.getKey());}return r;
    }
    synchronized void invalidate(){for(var r:requests.values())if(!r.handled){r.cancel("Provider or trading state changed");}}
    synchronized void mark(String contract,CommodityBroker.Quote q,Instant now){if(q==null||!q.fresh(now,CommodityBroker.TRADED_WITHIN))return;for(var r:requests.values())if(!r.invalid&&now.isBefore(r.deadline)&&r.context.contract().key().equals(contract)){// A candidate that hits its original stop while waiting must not be revived. Keep the whole request conservative.
        for(var c:r.candidates)if(c.plan().side()*(q.last()-c.stop())<=0){r.invalidCandidates.add(c.plan().id());}}}
    synchronized List<Request> due(Instant now){var out=new ArrayList<Request>();for(var r:requests.values()){if(r.handled)continue;if(!provider.current(r.selection)||!now.isBefore(r.deadline)){r.cancel("Provider changed or response deadline expired");}if(!r.status.equals("PENDING")){r.handled=true;out.add(r);}}return out;}
    synchronized List<Map<String,Object>> view(){return requests.values().stream().sorted(Comparator.comparing((Request r)->r.context.asOf()).reversed()).limit(40).map(Request::view).toList();}
    void shutdown(){worker.shutdownNow();}
}
