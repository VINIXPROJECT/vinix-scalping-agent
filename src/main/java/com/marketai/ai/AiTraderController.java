package com.marketai.ai;

import com.marketai.strategy.ShadowTracker;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/** AI trader: status, shadow readiness, decision log, and the OFF / SHADOW / LIVE switch. */
@RestController
@RequestMapping("/api/v1/ai-trader")
public class AiTraderController {
    private final AiTrader ai;
    private final ShadowTracker shadow;

    public AiTraderController(AiTrader ai, ShadowTracker shadow) { this.ai = ai; this.shadow = shadow; }

    @GetMapping
    public Map<String, Object> status() { return ai.status(shadow.stats()); }

    /** How Claude answered today: model, thinking level, answers, cut-off answers, failures and average seconds per kind of work. */
    @GetMapping("/health")
    public java.util.List<Map<String, Object>> health() { return ai.health(); }

    /** One tiny request to check the key, credits and model. */
    @PostMapping("/test")
    public Map<String, Object> test() { return ai.testConnection(); }

    /** Who decides for index trading: OWN, CLAUDE or HYBRID. Risk limits and exits stay the same either way. */
    @GetMapping("/brain")
    public Map<String, Object> brain() { return ai.providerStatus(); }
    @PostMapping("/brain")
    public Map<String, Object> setBrain(@RequestParam(name = "value") String value) {
        try { ai.setBrain(value); } catch (IllegalArgumentException e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage()); } catch (IllegalStateException e) { throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage()); }
        return brain();
    }

    /** LIVE needs confirm=LIVE, and (only when ai.trader.require-proof is on) at least one part (judging or own ideas) proven in shadow. */
    @PostMapping("/mode")
    public Map<String, Object> mode(@RequestParam(name = "value") String value, @RequestParam(name = "confirm", defaultValue = "") String confirm) {
        AiTrader.Mode m;
        try { m = AiTrader.Mode.valueOf(value.trim().toUpperCase(java.util.Locale.ROOT)); }
        catch (IllegalArgumentException e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Mode must be OFF, SHADOW or LIVE"); }
        if (m == AiTrader.Mode.LIVE) {
            if (!"LIVE".equals(confirm)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Type LIVE to let the AI place real orders");
            if (ai.requireProof() && ai.readiness(shadow.stats()).stream().noneMatch(AiTrader.Readiness::ready))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Not proven yet: the AI needs " + AiTrader.MIN_SHADOW_TRADES + " profitable shadow trades first");
        }
        try { ai.setMode(m); } catch (IllegalStateException e) { throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage()); }
        return status();
    }
}
