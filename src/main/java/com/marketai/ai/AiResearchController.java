package com.marketai.ai;
import com.marketai.paper.PaperController;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.util.*;

@RestController
@RequestMapping("/api/v1/ai")
public class AiResearchController {
    private final AiResearchService ai;
    private final PaperController paper;
    private final ObjectMapper mapper;
    public AiResearchController(AiResearchService ai,PaperController paper,ObjectMapper mapper){this.ai=ai;this.paper=paper;this.mapper=mapper;}
    @GetMapping("/status") public Map<String,Object> status(){return ai.status();}
    @PostMapping("/research") public Map<String,Object> research(@RequestParam(name="task", defaultValue="performance") String task) throws Exception {
        String prompt=switch(task){
            case "performance" -> "Review the supplied simulated trading performance, including limitations and realized versus unrealized results.";
            case "strategy" -> "Suggest testable strategy improvements and validation experiments. Do not claim live market knowledge.";
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Unknown research task");
        };
        var state=paper.status();
        var trades=(List<?>)state.get("trades");
        var recent=trades.subList(Math.max(0,trades.size()-30),trades.size());
        String data=mapper.writeValueAsString(Map.of("mode","LIVE_RECOMMENDATION","capital",state.get("capital"),"dailyPnl",state.get("dailyPnl"),"dailyTrades",state.get("dailyTrades"),"recentTrades",recent,"totalTradeRecords",trades.size()));
        return Map.of("analysis",ai.research(prompt,data),"scope","Latest 30 simulated trade records and current daily metrics");
    }
}
