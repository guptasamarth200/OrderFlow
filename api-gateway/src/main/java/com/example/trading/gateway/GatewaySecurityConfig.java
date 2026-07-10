package com.example.trading.gateway;

import com.example.trading.common.security.JwtTokenService;
import io.jsonwebtoken.Claims;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.web.server.WebFilter;

import java.util.List;

@Configuration
public class GatewaySecurityConfig {
    @Bean
    JwtTokenService jwtTokenService(@Value("${security.jwt.secret}") String secret) {
        return new JwtTokenService(secret, 900);
    }

    @Bean
    WebFilter jwtWebFilter(JwtTokenService jwtTokenService) {
        return (exchange, chain) -> {
            String value = exchange.getRequest().getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
            if (value == null || !value.startsWith("Bearer ")) {
                return chain.filter(exchange);
            }
            try {
                Claims claims = jwtTokenService.parse(value.substring(7));
                var auth = new UsernamePasswordAuthenticationToken(
                        claims.getSubject(),
                        "n/a",
                        List.of(new SimpleGrantedAuthority("ROLE_" + claims.get("role", String.class)))
                );
                return chain.filter(exchange).contextWrite(ReactiveSecurityContextHolder.withAuthentication(auth));
            } catch (RuntimeException ignored) {
                return chain.filter(exchange);
            }
        };
    }

    @Bean
    SecurityWebFilterChain securityWebFilterChain(ServerHttpSecurity http) {
        return http.csrf(ServerHttpSecurity.CsrfSpec::disable)
                .authorizeExchange(exchange -> exchange
                        .pathMatchers("/auth/**", "/actuator/**").permitAll()
                        .anyExchange().authenticated())
                .build();
    }
}
