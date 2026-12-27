package com.marketai.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.function.client.WebClient;

@Configuration
public class HttpConfig {
    @Bean
    WebClient upstoxWebClient(UpstoxProperties properties) {
        return WebClient.builder().baseUrl(properties.baseUrl())
                .defaultHeader("Accept", "application/json")
                // A month of 1-minute candles (history tests) is about 0.6 MB; Spring's default buffer is 256 KB.
                .codecs(c -> c.defaultCodecs().maxInMemorySize(16 * 1024 * 1024))
                .build();
    }
}
