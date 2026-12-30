package com.marketai.commodity;

import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** The strategy lab's screens. Paper only: nothing here can place an order. */
@RestController
@RequestMapping("/api/v1/commodity/lab")
public class LabController {
    private final LabView view; private final LabDesk lab; private final LabResearch research; private final CommodityMl ml;
    public LabController(LabView view, LabDesk lab, LabResearch research, CommodityMl ml) { this.view = view; this.lab = lab; this.research = research; this.ml = ml; }
    @org.springframework.beans.factory.annotation.Autowired private CommodityIntelligence intelligence;
    @GetMapping("/intelligence") public Map<String,Object> intelligence(){return intelligence.view();}
    @GetMapping public Map<String, Object> view() { return view.view(); }
    @PostMapping("/strategy") public Map<String, Object> strategy(@RequestParam("id") String id, @RequestParam("on") boolean on) { return run(() -> lab.set(id, on)); }
    @PostMapping("/stop") public Map<String, Object> stop(@RequestParam(name = "close", defaultValue = "false") boolean close) { return run(() -> lab.kill(close)); }
    @PostMapping("/resume") public Map<String, Object> resume() { return run(lab::resume); }
    @GetMapping("/research") public Map<String, Object> research() { return research.status(); }
    @PostMapping("/research") public Map<String, Object> start() { return research.start(); }
    @PostMapping("/model/approve") public Map<String, Object> approve(@RequestParam("set") String set) { return run(() -> ml.approve(set)); }
    @PostMapping("/model/back") public Map<String, Object> back(@RequestParam("set") String set) { return run(() -> ml.back(set)); }
    /** A refusal comes back with its reason, so the screen can say it. */
    private Map<String, Object> run(Runnable r) { String no = null; try { r.run(); } catch (IllegalArgumentException | IllegalStateException e) { no = e.getMessage(); } var m = view.view(); if (no != null) m.put("refused", no); return m; }
}
