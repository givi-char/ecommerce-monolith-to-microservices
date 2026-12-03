package com.givi.ecommerce.orderservice.security;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import jakarta.servlet.FilterChain;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class JwtParsingTests {
    private final String secret="unit-test-access-signing-key-thirty-two-bytes";
    private String token(String key, Date expiry) {
        return Jwts.builder().subject("test@example.invalid").claim("userId",42).claim("roles",List.of("ROLE_USER"))
                .expiration(expiry).signWith(Keys.hmacShaKeyFor(key.getBytes(StandardCharsets.UTF_8))).compact();
    }
    @AfterEach void clear(){SecurityContextHolder.clearContext();}
    @Test void authenticatedRequestParsesAndVerifiesTokenOnlyOnce() throws Exception {
        var jwt=spy(new OrderJwtUtil(secret));String token=token(secret,new Date(System.currentTimeMillis()+60000));
        var request=new MockHttpServletRequest();request.addHeader("Authorization","Bearer "+token);
        var chain=mock(FilterChain.class);
        var accounts=mock(AccountVerifier.class);
        when(accounts.verify(anyString())).thenReturn(new AccountVerifier.Account(42L,"test@example.invalid",List.of("ROLE_USER")));
        new JwtAuthenticationFilter(jwt,accounts).doFilter(request,new MockHttpServletResponse(),chain);
        verify(jwt,times(1)).parseClaims(token);
        assertThat(((OrderUserPrincipal)SecurityContextHolder.getContext().getAuthentication().getPrincipal()).getUserId()).isEqualTo(42L);
        verify(chain).doFilter(any(),any());
    }
    @Test void expiredAndWrongSignatureTokensRemainRejected() {
        var jwt=new OrderJwtUtil(secret);
        assertThat(jwt.validateToken(token(secret,new Date(System.currentTimeMillis()-10000)))).isFalse();
        assertThat(jwt.validateToken(token(secret+"wrong",new Date(System.currentTimeMillis()+60000)))).isFalse();
    }
    @Test void currentRolesReplaceOldTokenRolesAndRevokedAccountsAreRejected() throws Exception {
        var jwt=new OrderJwtUtil(secret);var accounts=mock(AccountVerifier.class);
        String token=Jwts.builder().subject("test@example.invalid").claim("userId",42).claim("roles",List.of("ROLE_ADMIN"))
                .expiration(new Date(System.currentTimeMillis()+60000)).signWith(Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8))).compact();
        when(accounts.verify(anyString())).thenReturn(new AccountVerifier.Account(42L,"test@example.invalid",List.of("ROLE_USER")));
        var request=new MockHttpServletRequest();request.addHeader("Authorization","Bearer "+token);
        new JwtAuthenticationFilter(jwt,accounts).doFilter(request,new MockHttpServletResponse(),mock(FilterChain.class));
        assertThat(SecurityContextHolder.getContext().getAuthentication().getAuthorities()).extracting("authority").containsExactly("ROLE_USER");
        SecurityContextHolder.clearContext();
        doThrow(new org.springframework.web.client.HttpClientErrorException(org.springframework.http.HttpStatus.UNAUTHORIZED)).when(accounts).verify(anyString());
        var response=new MockHttpServletResponse();var chain=mock(FilterChain.class);
        new JwtAuthenticationFilter(jwt,accounts).doFilter(request,response,chain);
        assertThat(response.getStatus()).isEqualTo(401);verifyNoInteractions(chain);
    }
}
