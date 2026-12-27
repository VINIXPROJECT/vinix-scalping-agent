package com.marketai.audit;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.NoSuchElementException;

@RestController
@RequestMapping("/api/v1/audit")
public class AuditController {
    private final AuditService service;
    private final NseReferenceFetcher nse;

    public AuditController(AuditService service, NseReferenceFetcher nse) { this.service = service; this.nse = nse; }

    /** What the NSE fetcher pulled, per source, with failures. */
    @GetMapping("/reference")
    public Map<String, Object> reference() { return Map.of("nse", nse.status(), "loaded", service.status()); }

    /** Pull NSE reference data now (runs in the background, takes a few minutes). */
    @PostMapping("/reference/refresh")
    public Map<String, Object> refresh() { return Map.of("started", nse.refresh(), "nse", nse.status()); }

    /** Latest audit reports (newest first) and data-loading status. */
    @GetMapping
    public Map<String, Object> latest() {
        return Map.of("status", service.status(), "reports", service.latest());
    }

    /** Run the audit on demand for one option instrument key, e.g. NSE_FO|12345 or BSE_FO|67890. */
    @GetMapping("/evaluate")
    public AuditReport evaluate(@RequestParam(name = "instrument") String instrument) {
        try { return service.evaluate(instrument); }
        catch (NoSuchElementException e) { throw new ResponseStatusException(HttpStatus.NOT_FOUND, e.getMessage()); }
    }
}
