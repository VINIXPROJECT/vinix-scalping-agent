package com.marketai.strategy;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/** The three-position trading mode: status, and the switch. Paper needs nothing; Semi-automatic and Fully automatic need confirm=LIVE and eligible=true. */
@RestController
@RequestMapping("/api/v1/mode")
public class TradingModeController {
    private final TradingMode mode;

    public TradingModeController(TradingMode mode) { this.mode = mode; }

    @GetMapping
    public Map<String, Object> status() { return mode.status(); }

    @PostMapping
    public Map<String, Object> set(@RequestParam(name = "to") String to, @RequestParam(name = "confirm", defaultValue = "") String confirm,
                                   @RequestParam(name = "eligible", defaultValue = "false") boolean eligible) {
        TradingMode.Mode target;
        try { target = TradingMode.Mode.valueOf(to.trim().toUpperCase(java.util.Locale.ROOT)); }
        catch (IllegalArgumentException e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose PAPER, SEMI or FULL"); }
        var r = mode.set(target, confirm, eligible);
        if (!r.ok()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, r.error());
        return mode.status();
    }
}
