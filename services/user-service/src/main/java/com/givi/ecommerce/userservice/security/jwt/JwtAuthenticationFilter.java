package com.givi.ecommerce.userservice.security.jwt;

import com.givi.ecommerce.userservice.security.userdetails.CustomUserDetailsService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import org.springframework.beans.factory.annotation.Value;

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    @Value("${management.server.port:-1}")
    private int managementPort;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return request.getLocalPort() == managementPort;
    }

    private final JwtUtil jwtUtil;
    private final CustomUserDetailsService userDetailsService;

    public JwtAuthenticationFilter(
            JwtUtil jwtUtil,
            CustomUserDetailsService userDetailsService
    ) {
        this.jwtUtil = jwtUtil;
        this.userDetailsService = userDetailsService;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {

        String path = request.getRequestURI();

        boolean publicEndpoint =
                path.startsWith("/api/v1/auth/")
                        || path.equals("/actuator/health")
                        || path.equals("/error");

        if (publicEndpoint) {
            filterChain.doFilter(request, response);
            return;
        }

        String authorizationHeader =
                request.getHeader("Authorization");

        if (authorizationHeader == null
                || !authorizationHeader.startsWith("Bearer ")) {

            sendUnauthorized(
                    response,
                    "JWT token is required"
            );
            return;
        }

        String token =
                authorizationHeader.substring(7);

        String username;
        Long userId;

        try {
            var claims = jwtUtil.parseAccessClaims(token);
            username = claims.getSubject();
            Number id = claims.get("userId", Number.class);
            if (username == null || username.isBlank() || id == null || id.longValue() <= 0)
                throw new IllegalArgumentException("Missing account identity");
            userId = id.longValue();
        } catch (Exception exception) {

            sendUnauthorized(
                    response,
                    "Invalid JWT token"
            );
            return;
        }

        if (username != null
                && SecurityContextHolder
                .getContext()
                .getAuthentication() == null) {

            UserDetails userDetails;
            try {
                userDetails = userDetailsService.loadUserForAccessToken(username);
            } catch (org.springframework.security.core.userdetails.UsernameNotFoundException exception) {
                sendUnauthorized(response, "Account no longer exists");
                return;
            } catch (org.springframework.dao.DataAccessException | org.springframework.security.authentication.AuthenticationServiceException exception) {
                response.setStatus(503);
                response.setContentType("application/json");
                response.getWriter().write("{\"status\":503,\"error\":\"Service Unavailable\"}");
                return;
            }
            if (!(userDetails instanceof com.givi.ecommerce.userservice.security.userdetails.CustomUserDetails account)
                    || !userId.equals(account.getUser().getId()) || !username.equals(account.getUser().getEmail())) {
                sendUnauthorized(response, "Token account identity does not match");
                return;
            }

            if (!userDetails.isEnabled() || !userDetails.isAccountNonLocked()
                    || !userDetails.isAccountNonExpired() || !userDetails.isCredentialsNonExpired()) {
                sendUnauthorized(response, "Account is inactive or locked");
                return;
            }

            UsernamePasswordAuthenticationToken authentication =
                    new UsernamePasswordAuthenticationToken(
                            userDetails,
                            null,
                            userDetails.getAuthorities()
                    );

            authentication.setDetails(
                    new WebAuthenticationDetailsSource()
                            .buildDetails(request)
            );

            SecurityContextHolder
                    .getContext()
                    .setAuthentication(authentication);
        }

        filterChain.doFilter(request, response);
    }

    private void sendUnauthorized(
            HttpServletResponse response,
            String message
    ) throws IOException {

        response.setStatus(
                HttpServletResponse.SC_UNAUTHORIZED
        );

        response.setContentType(
                "application/json"
        );

        response.setCharacterEncoding(
                "UTF-8"
        );

        response.getWriter().write(
                """
                {
                  "status": 401,
                  "error": "Unauthorized",
                  "message": "%s"
                }
                """.formatted(message)
        );
    }
}
