package com.marketai.controller;
import com.marketai.paper.PaperController;
import com.marketai.domain.OptionInstrument;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.util.*;
import java.time.LocalDate;
import java.math.BigDecimal;
@RestController @RequestMapping("/api/v1/paper-universe")
public class PaperUniverseController {
 private final NseOptionsController nse; private final PaperController paper;
 public PaperUniverseController(NseOptionsController nse,PaperController paper){this.nse=nse;this.paper=paper;}
 private OptionInstrument instrument(NseOptionsController.Contract c){return new OptionInstrument(c.key(),c.symbol(),c.symbol()+" "+c.strike()+" "+c.type()+" "+c.expiry(),BigDecimal.valueOf(c.strike()),LocalDate.parse(c.expiry()),c.type(),c.lotSize(),null,"UPSTOX_LIVE");}
 @GetMapping("/contracts") public Object contracts(@RequestParam("underlying") String underlying,@RequestParam("expiry") String expiry){return nse.catalog().stream().filter(c->c.underlying().equals(underlying)&&c.expiry().equals(expiry)).sorted(Comparator.comparingDouble(NseOptionsController.Contract::strike).thenComparing(NseOptionsController.Contract::type)).toList();}
 @PostMapping("/watch") public Object watch(@RequestParam("underlying") String underlying,@RequestParam("expiry") String expiry,@RequestParam("center") double center){var selected=nse.catalog().stream().filter(c->c.underlying().equals(underlying)&&c.expiry().equals(expiry)).sorted(Comparator.comparingDouble(c->Math.abs(c.strike()-center))).limit(40).map(this::instrument).toList();if(selected.isEmpty())throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"No matching contracts");paper.watch(selected);return paper.status();}
 @PostMapping("/select") public Object select(@RequestParam("key") String key){var c=nse.catalog().stream().filter(x->x.key().equals(key)).findFirst().orElseThrow(()->new ResponseStatusException(HttpStatus.BAD_REQUEST,"Unknown NSE contract"));paper.addWatch(instrument(c));return paper.status();}
}
