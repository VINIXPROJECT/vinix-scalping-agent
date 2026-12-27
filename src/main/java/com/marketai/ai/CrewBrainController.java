package com.marketai.ai;

import com.marketai.strategy.ShadowTracker;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** What the AI brain for Scout, Strategist and Hunter last said, and how its paper trades are doing. */
@RestController
@RequestMapping("/api/v1/brain")
public class CrewBrainController {
    private final CrewBrain brain;
    private final ShadowTracker shadow;

    private final com.marketai.paper.PaperController paper;

    public CrewBrainController(CrewBrain brain, ShadowTracker shadow, com.marketai.paper.PaperController paper) { this.brain = brain; this.shadow = shadow; this.paper = paper; }

    @GetMapping
    public Map<String, Object> status() { return brain.status(shadow.closedAll(), !paper.liveOrdersOn()); }

    /** Switches one agent on or off. */
    @org.springframework.web.bind.annotation.PostMapping("/agent")
    public Map<String, Object> agent(@org.springframework.web.bind.annotation.RequestParam(name = "name") String name, @org.springframework.web.bind.annotation.RequestParam(name = "on") boolean on) {
        try { brain.setOn(name, on); } catch (IllegalArgumentException e) { throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, e.getMessage()); }
        return status();
    }
}
