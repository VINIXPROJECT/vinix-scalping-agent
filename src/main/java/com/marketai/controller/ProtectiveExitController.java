package com.marketai.controller;

import com.marketai.market.MarketTickService;
import com.marketai.phase4.Journal;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.math.BigDecimal;
import java.time.*;
import java.util.Map;

/** Sandbox-only protective exit rehearsal. Never adopts live account positions. */
@RestController
@RequestMapping("/api/v1/broker/protection")
public class ProtectiveExitController {
    public record Arm(String instrument, int quantity, BigDecimal fillPrice, String confirmation) {}
    public record State(String instrument, int quantity, BigDecimal fillPrice, BigDecimal stop,
                        BigDecimal target, String status, String detail) {}
    private final Journal journal;
    private final MarketTickService ticks;
    private final BrokerSandboxController sandbox;
    private State state;
    public ProtectiveExitController(Journal journal, MarketTickService ticks, BrokerSandboxController sandbox) {
        this.journal=journal; this.ticks=ticks; this.sandbox=sandbox;
        state=journal.load("sandbox-protection",State.class).orElse(null);
    }
    private void save(State next) { journal.save("sandbox-protection",next); state=next; }
    @GetMapping public synchronized Object status() {
        return Map.of("mode","SANDBOX_ONLY", "protection",state==null?Map.of("status","NOT_ARMED"):state);
    }
    @PostMapping("/arm") public synchronized Object arm(@RequestBody Arm r) {
        if(state!=null) throw new ResponseStatusException(HttpStatus.CONFLICT,"Existing protection record must be reviewed; no automatic rearming");
        if(!"SANDBOX ONLY".equals(r.confirmation()) || r.instrument()==null || !r.instrument().matches("NSE_FO\\|[0-9]+") || r.quantity()<=0 || r.fillPrice()==null || r.fillPrice().signum()<=0)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Provide sandbox rehearsal fill, quantity and confirmation");
        save(new State(r.instrument(),r.quantity(),r.fillPrice(),r.fillPrice().multiply(new BigDecimal("0.95")),r.fillPrice().multiply(new BigDecimal("1.10")),"ARMED","User-supplied sandbox rehearsal fill; not broker verified"));
        return status();
    }
    @PostMapping("/disarm") public synchronized Object disarm() {
        if(state!=null && "ARMED".equals(state.status())) transition("DISARMED","Monitoring stopped; no order placed");
        return status();
    }
    private void transition(String status,String detail) { save(new State(state.instrument(),state.quantity(),state.fillPrice(),state.stop(),state.target(),status,detail)); }
    @Scheduled(scheduler="protection",fixedDelay=1000) public synchronized void monitor() {
        if(state==null || !"ARMED".equals(state.status())) return;
        var now=ZonedDateTime.now(ZoneId.of("Asia/Kolkata"));
        if(now.getDayOfWeek().getValue()>5 || now.toLocalTime().isBefore(LocalTime.of(9,15)) || !now.toLocalTime().isBefore(LocalTime.of(15,30))) return;
        var tick=ticks.fresh(state.instrument());
        if(tick==null || tick.bid()==null || tick.bid().signum()<=0 || tick.bidQty()<state.quantity()) return;
        var bid=tick.bid();
        String reason=bid.compareTo(state.stop())<=0?"STOP_LOSS":bid.compareTo(state.target())>=0?"TARGET":null;
        if(reason==null) return;
        // Persist intent before network call. Never retry an ambiguous submission.
        transition("SUBMITTING",reason);
        try {
            var response=sandbox.place(new BrokerSandboxController.Request(state.instrument(),state.quantity(),bid,"SELL","SANDBOX ONLY"));
            transition("REVIEW_REQUIRED",reason+" sandbox response: "+response);
        } catch(Exception e) { transition("REVIEW_REQUIRED",reason+" submission failed or uncertain; reconcile manually"); }
    }
}
