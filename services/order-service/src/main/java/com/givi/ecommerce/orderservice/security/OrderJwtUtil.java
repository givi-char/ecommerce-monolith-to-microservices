package com.givi.ecommerce.orderservice.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.List;

@Component
public class OrderJwtUtil {

    private final io.jsonwebtoken.JwtParser parser;

    public OrderJwtUtil(
            @Value("${security.jwt.access-secret}")
            String accessSecret
    ) {
        var key = Keys.hmacShaKeyFor(accessSecret.getBytes(StandardCharsets.UTF_8));
        this.parser = Jwts.parser().verifyWith(key).build();
        parser.parseSignedClaims(Jwts.builder().subject("__readiness__").claim("userId", -1).signWith(key).compact());
    }

    public boolean validateToken(
            String token
    ) {

        try {

            parseClaims(token);

            return true;

        } catch (
                JwtException
                | IllegalArgumentException exception
        ) {

            return false;
        }
    }

    public Claims parseClaims(
            String token
    ) {

        return parser
                .parseSignedClaims(
                        token
                )
                .getPayload();
    }

    public Long getUserId(
            String token
    ) {

        Number userId =
                parseClaims(token)
                        .get(
                                "userId",
                                Number.class
                        );

        if (userId == null) {
            return null;
        }

        return userId.longValue();
    }

    public String getEmail(
            String token
    ) {

        return parseClaims(token)
                .getSubject();
    }

    public List<String> getRoles(
            String token
    ) {

        Object roles =
                parseClaims(token)
                        .get("roles");

        if (roles instanceof List<?>) {

            return ((List<?>) roles)
                    .stream()
                    .map(Object::toString)
                    .toList();
        }

        return List.of();
    }
}
