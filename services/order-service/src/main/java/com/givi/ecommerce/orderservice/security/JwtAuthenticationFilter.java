package com.givi.ecommerce.orderservice.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

@Component
public class JwtAuthenticationFilter
        extends OncePerRequestFilter {

    private final OrderJwtUtil orderJwtUtil;
    private final AccountVerifier accounts;

    public JwtAuthenticationFilter(
            OrderJwtUtil orderJwtUtil, AccountVerifier accounts
    ) {
        this.orderJwtUtil = orderJwtUtil;
        this.accounts = accounts;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {

        String authorizationHeader =
                request.getHeader(
                        "Authorization"
                );

        if (authorizationHeader == null
                || !authorizationHeader.startsWith(
                "Bearer "
        )) {

            filterChain.doFilter(
                    request,
                    response
            );

            return;
        }

        String token =
                authorizationHeader.substring(7);

        io.jsonwebtoken.Claims claims;
        try {
            claims = orderJwtUtil.parseClaims(token);
        } catch (io.jsonwebtoken.JwtException | IllegalArgumentException exception) {

            filterChain.doFilter(
                    request,
                    response
            );

            return;
        }

        Number claimId = claims.get("userId", Number.class);
        String email = claims.getSubject();
        if (claimId == null || email == null || email.isBlank()) {
            filterChain.doFilter(request, response);
            return;
        }
        Long userId = claimId.longValue();

        AccountVerifier.Account current;
        try { current=accounts.verify(authorizationHeader); }
        catch(org.springframework.web.client.RestClientResponseException exception) {
            response.setStatus(exception.getStatusCode().value()==401?401:503);return;
        } catch(RuntimeException exception) {response.setStatus(503);return;}
        if(!userId.equals(current.id())||!email.equals(current.email())){response.setStatus(401);return;}
        List<SimpleGrantedAuthority> authorities = current.roles()
                        .stream()
                        .map(SimpleGrantedAuthority::new)
                        .toList();

        OrderUserPrincipal principal =
                new OrderUserPrincipal(
                        userId,
                        email
                );

        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken(
                        principal,
                        null,
                        authorities
                );

        SecurityContextHolder
                .getContext()
                .setAuthentication(authentication);

        filterChain.doFilter(
                request,
                response
        );
    }
}
