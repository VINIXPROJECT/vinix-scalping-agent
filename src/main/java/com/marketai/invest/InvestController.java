package com.marketai.invest;

import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** Stock ideas agent: status, scan now, stop. The agent only sends Telegram messages; it never places orders. */
@RestController
@RequestMapping("/api/v1/invest")
public class InvestController {
    private final InvestAgent agent;
    public InvestController(InvestAgent agent) { this.agent = agent; }

    @GetMapping public Map<String, Object> status() { return agent.status(); }

    @PostMapping("/scan") public Map<String, Object> scan() { agent.start(); return agent.status(); }

    @PostMapping("/stop") public Map<String, Object> stop() { agent.stop(); return agent.status(); }
}
