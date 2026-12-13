package com.banking.apigateway.security;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import javax.crypto.SecretKey;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

/** Verifies HS256 tokens (signature, expiry, issuer) using the jjwt library. */
public class JwtVerifier {

    public record Principal(String subject, List<String> roles) {
        public boolean hasRole(String role) {
            return roles.contains(role);
        }
    }

    private final SecretKey key;
    private final String issuer;

    public JwtVerifier(String secret, String issuer) {
        // hmacShaKeyFor rejects keys shorter than 256 bits, so a weak secret fails fast at startup.
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.issuer = issuer;
    }

    public Optional<Principal> verify(String token) {
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(key)
                    .requireIssuer(issuer)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();
            String subject = claims.getSubject();
            if (subject == null || subject.isBlank()) {
                return Optional.empty();
            }
            Object rawRoles = claims.get("roles");
            List<String> roles = rawRoles instanceof List<?> list
                    ? list.stream().map(String::valueOf).toList()
                    : List.of();
            return Optional.of(new Principal(subject, roles));
        } catch (JwtException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
