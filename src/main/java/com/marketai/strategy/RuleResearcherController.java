package com.marketai.strategy;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/** Rule researcher: status for the dashboard, and a button to run the research now (it also runs by itself after 15:40 on trading days). */
@RestController
@RequestMapping("/api/v1/researcher")
public class RuleResearcherController {
    private final RuleResearcher researcher;

    public RuleResearcherController(RuleResearcher researcher) { this.researcher = researcher; }

    @GetMapping
    public Map<String, Object> status() { return researcher.status(); }

    @PostMapping("/run")
    public Map<String, Object> run() {
        String today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).toString();
        String result = researcher.run(today);
        if (result.startsWith("Turn the AI") || result.startsWith("A research run")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, result);
        return researcher.status();
    }
}
