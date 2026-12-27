package com.marketai.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import java.util.Map;

@RestController
public class HealthController {
    @GetMapping("/api/v1/agent/status")
    public Map<String,Object> status() {
        return Map.of("application","indian-options-scalping-agent",
                "mode","PAPER","liveOrderExecutionEnabled",false,
                "approvalRequired",true);
    }
}
