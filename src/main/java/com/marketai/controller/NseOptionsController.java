package com.marketai.controller;

import com.fasterxml.jackson.databind.*;
import com.marketai.upstox.UpstoxMarketDataService;
import com.marketai.upstox.UpstoxTokenService;
import com.marketai.paper.LotSizing;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.net.*;
import java.net.http.*;
import java.time.*;
import java.util.*;
import java.util.zip.GZIPInputStream;

@RestController
@RequestMapping("/api/v1/nse-options")
public class NseOptionsController {
    private final ObjectMapper mapper;
    private final UpstoxMarketDataService market;
    private final UpstoxTokenService tokens;
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private static final ZoneId IST=ZoneId.of("Asia/Kolkata");
    public record Contract(String key,String underlying,String symbol,String type,String expiry,double strike,int lotSize,java.math.BigDecimal tickSize){}
    private List<Contract> catalog=List.of();
    private Instant loaded=Instant.EPOCH;
    public NseOptionsController(ObjectMapper mapper,UpstoxMarketDataService market,UpstoxTokenService tokens){this.mapper=mapper;this.market=market;this.tokens=tokens;}
    /** Underlying to its nearest future that has not expired: the traded volume an index itself does not have. Filled together with the options list. */
    private record Future(String key,LocalDate expiry){}
    private Map<String,Future> nearFutures=Map.of();
    private volatile Map<String,Set<String>> expiryDays=Map.of();
    static Map<String,Set<String>> expiryDays(List<Contract> all){var m=new HashMap<String,Set<String>>();for(var c:all)m.computeIfAbsent(c.underlying(),k->new HashSet<>()).add(c.expiry());return m;}
    /** Do options of this index or share expire on that day? Null when its contracts are not loaded. Reads the last loaded list only: it never loads, so it can never hold up a trade. */
    public Boolean expiresOn(String underlying,LocalDate day){var d=underlying==null?null:expiryDays.get(underlying);return d==null?null:d.contains(day.toString());}
    public Map<String,String> futures(){try{catalog();}catch(ResponseStatusException e){synchronized(this){if(nearFutures.isEmpty())throw e;}}var out=new HashMap<String,String>();synchronized(this){nearFutures.forEach((k,f)->out.put(k,f.key()));}return out;}
    private String bseStatus="not loaded";
    /** NSE_FO options (NIFTY, BANKNIFTY, other indices and all F&O stocks) plus BSE index options (SENSEX, BANKEX). BSE is optional: if it fails, NSE still loads. */
    public synchronized List<Contract> catalog(){
        if(!catalog.isEmpty() && loaded.plus(Duration.ofHours(1)).isAfter(Instant.now()))return catalog;
        try {
            var result=new ArrayList<Contract>();var fut=new HashMap<String,Future>();
            load("NSE","NSE_FO",result,fut);
            int before=result.size();
            try{load("BSE","BSE_FO",result,fut);bseStatus="loaded "+(result.size()-before)+" BSE index options";}
            catch(InterruptedException e){throw e;}
            catch(Exception e){bseStatus="BSE master unavailable: "+e.getMessage();}
            if(result.isEmpty())throw new IllegalStateException("Empty options master");
            catalog=List.copyOf(result);expiryDays=expiryDays(catalog);nearFutures=keep(nearFutures,fut,LocalDate.now(IST));loaded=Instant.now();return catalog;
        }catch(Exception e){if(e instanceof InterruptedException)Thread.currentThread().interrupt();throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Instrument master unavailable: "+e.getMessage());}
    }
    /** A future that is missing from a new list only because one exchange's file failed is kept until it expires. */
    private static Map<String,Future> keep(Map<String,Future> old,Map<String,Future> now,LocalDate today){var m=new HashMap<>(now);old.forEach((k,f)->{if(!f.expiry().isBefore(today))m.putIfAbsent(k,f);});return Map.copyOf(m);}
    private void load(String exchange,String segment,List<Contract> result,Map<String,Future> fut) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("https://assets.upstox.com/market-quote/instruments/exchange/"+exchange+".json.gz")).timeout(Duration.ofSeconds(45)).GET().build();
        var response=http.send(request,HttpResponse.BodyHandlers.ofByteArray());
        if(response.statusCode()!=200)throw new IllegalStateException(exchange+" instrument master HTTP "+response.statusCode());
        try(var in=new GZIPInputStream(new java.io.ByteArrayInputStream(response.body()))){
            for(JsonNode n:mapper.readTree(in)){
                String type=n.path("instrument_type").asText(), key=n.path("instrument_key").asText(), underlying=n.path("underlying_key").asText();
                if(type.equals("FUT")&&n.path("segment").asText().equals(segment)&&!key.isBlank()&&!underlying.isBlank()&&(segment.equals("NSE_FO")||underlying.startsWith("BSE_INDEX|"))){
                    var day=Instant.ofEpochMilli(n.path("expiry").asLong()).atZone(IST).toLocalDate();
                    if(!day.isBefore(LocalDate.now(IST)))fut.merge(underlying,new Future(key,day),(a,b)->b.expiry().isBefore(a.expiry())?b:a);
                    continue;
                }
                if(!n.path("segment").asText().equals(segment)||!Set.of("CE","PE").contains(type)||key.isBlank()||underlying.isBlank())continue;
                if(segment.equals("BSE_FO")&&!underlying.startsWith("BSE_INDEX|"))continue; // BSE stock options are illiquid: indices only
                var expiry=Instant.ofEpochMilli(n.path("expiry").asLong()).atZone(IST).toLocalDate();
                if(expiry.isBefore(LocalDate.now(IST))||n.path("lot_size").asInt()<=0)continue;
                result.add(new Contract(key,underlying,n.path("underlying_symbol").asText(),type,expiry.toString(),n.path("strike_price").asDouble(),n.path("lot_size").asInt(),n.path("tick_size").decimalValue().movePointLeft(2)));
            }
        }
    }
    @GetMapping("/underlyings") public Object underlyings(){var list=catalog();var groups=new TreeMap<String,Map<String,Object>>();for(var c:list)groups.putIfAbsent(c.underlying(),Map.of("key",c.underlying(),"symbol",c.symbol()));return Map.of("underlyings",groups.values(),"contractCount",list.size(),"loadedAt",loaded.toString(),"authenticated",tokens.hasToken(),"bse",bseStatus);}
    @GetMapping("/expiries") public Object expiries(@RequestParam("underlying") String underlying){return catalog().stream().filter(c->c.underlying().equals(underlying)).map(Contract::expiry).distinct().sorted().toList();}
    @GetMapping("/chain") public Object chain(@RequestParam("underlying") String underlying,@RequestParam("expiry") String expiry){
        var contracts=catalog().stream().filter(c->c.underlying().equals(underlying)&&c.expiry().equals(expiry)).sorted(Comparator.comparingDouble(Contract::strike).thenComparing(Contract::type)).toList();
        if(contracts.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"No matching contracts");
        var quotes=new HashMap<String,com.marketai.domain.OptionQuote>();
        if(tokens.hasToken())try{for(var q:market.getOptionChain(underlying,expiry))quotes.put(q.instrumentKey(),q);}catch(Exception e){throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,"Upstox quote request failed; check login and API access");}
        var rows=new ArrayList<Map<String,Object>>();
        for(var c:contracts){var row=new LinkedHashMap<String,Object>();row.put("contract",c);var q=quotes.get(c.key());row.put("quote",q);row.put("budget",q!=null&&q.ask().signum()>0?LotSizing.budget(q.ask().doubleValue(),c.lotSize(),100000,500):null);rows.add(row);}
        return Map.of("mode",tokens.hasToken()?"UPSTOX_SNAPSHOT":"CATALOG_ONLY","retrievedAt",Instant.now().toString(),"rows",rows);
    }
}
