package com.marketai.controller;
import com.marketai.autonomy.CandleWarmup;
import org.springframework.web.bind.annotation.*;
@RestController
public class WarmupStatusController {
 private final CandleWarmup warmup;
 public WarmupStatusController(CandleWarmup warmup){this.warmup=warmup;}
 @GetMapping("/api/v1/history/warmup") public Object progress(){return warmup.progress();}
}
