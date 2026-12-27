package com.marketai.ai;

import com.marketai.strategy.ShadowTracker;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** Stock picker agent (shadow only): its latest picks, how rule signals did on picked underlyings, and its own on/off switch. */
@RestController
@RequestMapping("/api/v1/picker")
public class PickerController {
    private final PickerAgent agent;
    private final ShadowTracker shadow;

    public PickerController(PickerAgent agent, ShadowTracker shadow) { this.agent = agent; this.shadow = shadow; }

    @GetMapping
    public Map<String, Object> status() { return agent.status(shadow.closedRuleTrades()); }

    /** Turns only this agent on or off; it never blocks or changes a suggestion either way. */
    @PostMapping("/switch")
    public Map<String, Object> toggle(@RequestParam(name = "on") boolean on) {
        agent.setOn(on);
        return status();
    }
}
