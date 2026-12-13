package com.banking.apigateway.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;
import java.util.Optional;

import javax.crypto.SecretKey;

import org.junit.jupiter.api.Test;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import io.jsonwebtoken.security.WeakKeyException;

class JwtVerifierTest {

    private static final String SECRET = "0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final String ISSUER = "banking-system";

    private final JwtVerifier verifier = new JwtVerifier(SECRET, ISSUER);

    private String token(String secret, String issuer, String subject, Date expiry, List<String> roles) {
        SecretKey key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        return Jwts.builder().subject(subject).issuer(issuer).claim("roles", roles)
                .expiration(expiry).signWith(key).compact();
    }

    private Date inOneHour() {
        return new Date(System.currentTimeMillis() + 3_600_000);
    }

    @Test
    void acceptsValidToken() {
        Optional<JwtVerifier.Principal> p =
                verifier.verify(token(SECRET, ISSUER, "alice", inOneHour(), List.of("USER", "ADMIN")));
        assertTrue(p.isPresent());
        assertEquals("alice", p.get().subject());
        assertTrue(p.get().hasRole("ADMIN"));
    }

    @Test
    void rejectsExpiredToken() {
        String t = token(SECRET, ISSUER, "alice", new Date(System.currentTimeMillis() - 1000), List.of());
        assertTrue(verifier.verify(t).isEmpty());
    }

    @Test
    void rejectsWrongSignature() {
        String t = token("ffffffffffffffffffffffffffffffffffffffffffffffff", ISSUER, "alice", inOneHour(), List.of());
        assertTrue(verifier.verify(t).isEmpty());
    }

    @Test
    void rejectsWrongIssuer() {
        assertTrue(verifier.verify(token(SECRET, "someone-else", "alice", inOneHour(), List.of())).isEmpty());
    }

    @Test
    void rejectsGarbage() {
        assertTrue(verifier.verify("not-a-jwt").isEmpty());
    }

    @Test
    void refusesWeakSecretAtStartup() {
        assertThrows(WeakKeyException.class, () -> new JwtVerifier("short", ISSUER));
    }
}
