package com.marketai.commodity;

import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** The screen of Natural Gas Mini-2. Its switch only stops and starts paper trades; nothing here can place an order. */
@RestController
@RequestMapping("/api/v1/commodity/ng2")
public class NatGas2Controller {
    private final NatGas2Desk desk;
    public NatGas2Controller(NatGas2Desk desk) { this.desk = desk; }
    @GetMapping public Map<String, Object> view() { return desk.view(); }
    @PostMapping("/on") public Map<String, Object> on() { desk.on(true); return desk.view(); }
    @PostMapping("/off") public Map<String, Object> off() { desk.on(false); return desk.view(); }
}
