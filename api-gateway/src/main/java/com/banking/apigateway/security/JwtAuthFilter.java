package com.banking.apigateway.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

import com.banking.apigateway.security.GatewayAccessPolicy.Access;

import reactor.core.publisher.Mono;

@Component
public class JwtAuthFilter implements GlobalFilter, Ordered {

    public static final String USER_ID_HEADER = "X-User-Id";
    public static final String USER_ROLES_HEADER = "X-User-Roles";

    private final GatewayAccessPolicy policy = new GatewayAccessPolicy();
    private final JwtVerifier verifier;
    private final String adminRole;

    public JwtAuthFilter(
            @Value("${security.jwt.secret}") String secret,
            @Value("${security.jwt.issuer}") String issuer,
            @Value("${security.jwt.admin-role}") String adminRole) {
        this.verifier = new JwtVerifier(secret, issuer);
        this.adminRole = adminRole;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        Access access = policy.classify(request.getMethod().name(), request.getURI().getPath());

        // Never trust identity headers coming from outside.
        ServerHttpRequest.Builder cleaned = request.mutate().headers(h -> {
            h.remove(USER_ID_HEADER);
            h.remove(USER_ROLES_HEADER);
        });

        if (access == Access.PUBLIC) {
            return chain.filter(exchange.mutate().request(cleaned.build()).build());
        }
        if (access == Access.REJECT) {
            return reject(exchange, HttpStatus.BAD_REQUEST);
        }
        if (access == Access.INTERNAL_ONLY) {
            return reject(exchange, HttpStatus.FORBIDDEN);
        }

        String authorization = request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            return reject(exchange, HttpStatus.UNAUTHORIZED);
        }

        return verifier.verify(authorization.substring(7).trim())
                .map(principal -> {
                    if (access == Access.ADMIN && !principal.hasRole(adminRole)) {
                        return reject(exchange, HttpStatus.FORBIDDEN);
                    }
                    ServerHttpRequest authenticated = cleaned
                            .header(USER_ID_HEADER, principal.subject())
                            .header(USER_ROLES_HEADER, String.join(",", principal.roles()))
                            .build();
                    return chain.filter(exchange.mutate().request(authenticated).build());
                })
                .orElseGet(() -> reject(exchange, HttpStatus.UNAUTHORIZED));
    }

    private Mono<Void> reject(ServerWebExchange exchange, HttpStatus status) {
        exchange.getResponse().setStatusCode(status);
        return exchange.getResponse().setComplete();
    }

    @Override
    public int getOrder() {
        return -100;
    }
}
