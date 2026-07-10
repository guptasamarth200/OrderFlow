package com.example.trading.gateway;

import org.springframework.cloud.gateway.filter.ratelimit.KeyResolver;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import reactor.core.publisher.Mono;

@Configuration
public class RateLimitConfig {
    @Bean
    KeyResolver principalNameKeyResolver() {
        return exchange -> exchange.getPrincipal()
                .map(principal -> principal.getName())
                .defaultIfEmpty(exchange.getRequest().getRemoteAddress() == null ? "anonymous" : exchange.getRequest().getRemoteAddress().getAddress().getHostAddress())
                .flatMap(Mono::just);
    }
}
