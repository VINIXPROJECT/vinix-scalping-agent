package com.marketai.commodity;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/** The Commodity screen. Nothing here can place an order. */
@RestController
@RequestMapping("/api/v1/commodity")
public class CommodityController {
    private final CommodityDesk desk; private final CommodityBacktest test;
    public CommodityController(CommodityDesk desk, CommodityBacktest test) { this.desk = desk; this.test = test; }

    @GetMapping("/provider") public Map<String,Object> provider(){return desk.providerView();}
    @PostMapping("/provider") public Map<String,Object> provider(@RequestParam String value){try{return desk.setProvider(value);}catch(IllegalArgumentException e){throw new ResponseStatusException(HttpStatus.BAD_REQUEST,e.getMessage());}catch(IllegalStateException e){throw new ResponseStatusException(HttpStatus.CONFLICT,e.getMessage());}}
    @GetMapping public Map<String, Object> view() { var m = desk.view(); m.put("test", test.status()); return m; }
    @GetMapping("/chart") public Map<String, Object> chart(@RequestParam("id") String id) { try { return desk.chart(id); } catch (IllegalArgumentException e) { throw new ResponseStatusException(HttpStatus.NOT_FOUND, e.getMessage()); } }
    @PostMapping("/on") public Map<String, Object> on() { desk.on(true); return view(); }
    @PostMapping("/off") public Map<String, Object> off() { desk.on(false); return view(); }
    @PostMapping("/report") public Map<String, Object> report(@RequestParam("type") String type) { try { desk.confirmReport(type); return view(); } catch (IllegalArgumentException e) { throw new ResponseStatusException(HttpStatus.NOT_FOUND, e.getMessage()); } }
    @PostMapping("/history-test") public Map<String, Object> start() { return test.start(); }
}
