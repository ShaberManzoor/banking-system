package com.banking.apigateway.config;

import java.net.InetSocketAddress;

import org.springframework.cloud.gateway.filter.ratelimit.KeyResolver;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.banking.apigateway.security.JwtAuthFilter;

import reactor.core.publisher.Mono;

@Configuration
public class RateLimiterConfig {

    /** Rate-limit per authenticated user when known, otherwise per client IP. */
    @Bean
    public KeyResolver keyResolver() {
        return exchange -> {
            String user = exchange.getRequest().getHeaders().getFirst(JwtAuthFilter.USER_ID_HEADER);
            if (user != null && !user.isBlank()) {
                return Mono.just("user:" + user);
            }
            InetSocketAddress remote = exchange.getRequest().getRemoteAddress();
            String ip = (remote == null || remote.getAddress() == null)
                    ? "unknown" : remote.getAddress().getHostAddress();
            return Mono.just("ip:" + ip);
        };
    }
}
