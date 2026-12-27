package com.marketai.ai;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** What the AI exit watch has advised and how that advice turned out. */
@RestController
@RequestMapping("/api/v1/exit-watch")
public class ExitWatchController {
    private final ExitWatch watch;

    public ExitWatchController(ExitWatch watch) { this.watch = watch; }

    @GetMapping
    public Map<String, Object> status() { return watch.status(); }
}
