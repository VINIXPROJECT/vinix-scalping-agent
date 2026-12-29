package com.marketai.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * Three separate groups for the timed jobs. By default Spring runs them all on ONE thread, so while an agent waited for Claude (up to a minute) the stop checks and the
 * paper-trade tracking waited too. Now: "protection" = exits, order checks and price tracking, never held up by anything slow; "agents" = everything that asks an AI;
 * "taskScheduler" (the default) = the scan and the rest, still one after the other as before.
 * One job never overlaps itself: each one starts again only after it has finished.
 */
@Configuration
public class Schedulers {
    public static final String PROTECTION = "protection", AGENTS = "agents";

    private static ThreadPoolTaskScheduler pool(String name, int size) {
        var s = new ThreadPoolTaskScheduler();
        s.setPoolSize(size); s.setThreadNamePrefix(name + "-"); s.setDaemon(true);
        return s;
    }

    @Bean(name = "taskScheduler") public ThreadPoolTaskScheduler taskScheduler() { return pool("main-jobs", 1); }
    @Bean(name = PROTECTION) public ThreadPoolTaskScheduler protection() { return pool("protection", 5); }
    /** The commodity module has its own threads, so it can never hold up a stock job. */
    @Bean(name = "commodity") public ThreadPoolTaskScheduler commodity() { return pool("commodity", 6); }
    @Bean(name = AGENTS) public ThreadPoolTaskScheduler agents() { return pool("agents", 8); }
}
