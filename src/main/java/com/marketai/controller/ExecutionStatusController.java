package com.marketai.controller;
import com.marketai.broker.ExecutionLedger;
import org.springframework.web.bind.annotation.*;
@RestController
@RequestMapping("/api/v1/broker/execution")
public class ExecutionStatusController {
 private final ExecutionLedger ledger;
 public ExecutionStatusController(ExecutionLedger ledger){this.ledger=ledger;}
 @PostMapping("/emergency") public Object emergency(){ledger.emergency();return ledger.status();}
 @GetMapping public Object status(){return ledger.status();}
 /** Live orders on/off from the dashboard. On needs confirm=LIVE and eligible=true; off always works. */
 @PostMapping("/live") public Object live(@RequestParam(name="on") boolean on,@RequestParam(name="confirm",defaultValue="") String confirm,@RequestParam(name="eligible",defaultValue="false") boolean eligible){
  if(on&&!"LIVE".equals(confirm))throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,"Type LIVE to turn on real orders");
  try{return ledger.setLive(on,eligible);}catch(IllegalStateException e){throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,e.getMessage());}
 }
}
