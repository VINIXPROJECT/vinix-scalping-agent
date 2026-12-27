package com.marketai.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "upstox")
public record UpstoxProperties(String baseUrl, String accessToken,
                               String clientId, String clientSecret, String redirectUri,
                               String websocketMode, long reconnectDelayMs) {}
