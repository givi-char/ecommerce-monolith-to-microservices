package com.givi.ecommerce.userservice.security.jwt;

import com.givi.ecommerce.userservice.config.properties.JwtProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.util.Collection;
import java.util.Date;

@Component
public class JwtUtil {

    private final JwtProperties jwtProperties;
    private final Key accessKey;
    private final Key refreshKey;
    private final io.jsonwebtoken.JwtParser accessParser;
    private final io.jsonwebtoken.JwtParser refreshParser;

    public JwtUtil(
            JwtProperties jwtProperties
    ) {
        this.jwtProperties = jwtProperties;
        if(jwtProperties.getAccessSecret().equals(jwtProperties.getRefreshSecret()))
            throw new IllegalArgumentException("Access and refresh signing keys must be different");
        this.accessKey = Keys.hmacShaKeyFor(jwtProperties.getAccessSecret().getBytes(StandardCharsets.UTF_8));
        this.refreshKey = Keys.hmacShaKeyFor(jwtProperties.getRefreshSecret().getBytes(StandardCharsets.UTF_8));
        this.accessParser = Jwts.parserBuilder().setSigningKey(accessKey).build();
        this.refreshParser = Jwts.parserBuilder().setSigningKey(refreshKey).build();
    }

    private Key getAccessSigningKey() {

        return accessKey;
    }

    private Key getRefreshSigningKey() {

        return refreshKey;
    }

    public String generateAccessToken(
            Long userId,
            String username,
            Collection<String> roles
    ) {

        Date now = new Date();

        Date expiry =
                new Date(
                        now.getTime()
                                + jwtProperties
                                .getAccessTokenExpiration()
                );

        JwtBuilder builder =
                Jwts.builder()
                        .setSubject(username)
                        .setIssuedAt(now)
                        .setExpiration(expiry)
                        .claim(
                                "userId",
                                userId
                        );

        if (roles != null
                && !roles.isEmpty()) {

            builder.claim(
                    "roles",
                    roles.stream().toList()
            );

            builder.claim(
                    "role",
                    roles.iterator().next()
            );
        }

        return builder
                .signWith(
                        getAccessSigningKey(),
                        SignatureAlgorithm.HS256
                )
                .compact();
    }

    public String generateRefreshToken(
            String username
    ) {
        return generateRefreshToken(null,username);
    }

    public String generateRefreshToken(Long userId,String username) {

        Date now = new Date();

        Date expiry =
                new Date(
                        now.getTime()
                                + jwtProperties
                                .getRefreshTokenExpiration()
                );

        return Jwts.builder()
                .setId(java.util.UUID.randomUUID().toString())
                .setSubject(username)
                .claim("userId",userId)
                .setIssuedAt(now)
                .setExpiration(expiry)
                .claim(
                        "type",
                        "refresh"
                )
                .signWith(
                        getRefreshSigningKey(),
                        SignatureAlgorithm.HS256
                )
                .compact();
    }

    public boolean validateAccessToken(
            String token
    ) {

        try {

            parseAccessClaims(token);

            return true;

        } catch (
                JwtException
                | IllegalArgumentException exception
        ) {
            return false;
        }
    }

    public boolean validateRefreshToken(
            String token
    ) {

        try {

            Claims claims =
                    refreshParser
                            .parseClaimsJws(token)
                            .getBody();

            String type =
                    claims.get(
                            "type",
                            String.class
                    );

            return "refresh".equals(type);

        } catch (
                JwtException
                | IllegalArgumentException exception
        ) {
            return false;
        }
    }

    public String getUsernameFromAccessToken(
            String token
    ) {

        return parseAccessClaims(token).getSubject();
    }

    public Claims parseAccessClaims(String token) {
        return accessParser.parseClaimsJws(token).getBody();
    }

    public Long getUserIdFromAccessToken(
            String token
    ) {

        Number userId =
                parseAccessClaims(token)
                        .get(
                                "userId",
                                Number.class
                        );

        return userId.longValue();
    }

    public String getUsernameFromRefreshToken(
            String token
    ) {

        return refreshParser
                .parseClaimsJws(token)
                .getBody()
                .getSubject();
    }

    public Long getUserIdFromRefreshToken(String token) {
        Number id=refreshParser.parseClaimsJws(token).getBody().get("userId",Number.class);
        return id==null?null:id.longValue();
    }

    public long getRefreshExpirationSeconds() {

        return jwtProperties
                .getRefreshTokenExpiration()
                / 1000;
    }
}
