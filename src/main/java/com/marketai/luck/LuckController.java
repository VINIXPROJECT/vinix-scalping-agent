package com.marketai.luck;

import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** The screen of the paper scalper Luck. Its switches stop and start paper trades; nothing here can place an order. */
@RestController
@RequestMapping("/api/v1/luck")
public class LuckController {
    private final LuckDesk desk;
    public LuckController(LuckDesk desk) { this.desk = desk; }
    @GetMapping public Map<String, Object> view() { return desk.view(); }
    @PostMapping("/stop") public Map<String, Object> stop(@RequestParam(name = "close", defaultValue = "false") boolean close) { desk.off(close); return desk.view(); }
    @PostMapping("/start") public Map<String, Object> start() { desk.on(); return desk.view(); }
}
