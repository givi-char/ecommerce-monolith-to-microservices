package com.givi.ecommerce.userservice.security.authorization;

import com.givi.ecommerce.userservice.config.properties.JwtProperties;
import com.givi.ecommerce.userservice.entity.User;
import com.givi.ecommerce.userservice.enums.*;
import com.givi.ecommerce.userservice.security.jwt.*;
import com.givi.ecommerce.userservice.security.userdetails.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import jakarta.servlet.FilterChain;
import java.util.Set;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class JwtParsingTests {
    private JwtUtil jwt(long expiry) {
        var p=new JwtProperties();p.setAccessSecret("unit-test-access-signing-key-thirty-two-bytes");
        p.setRefreshSecret("unit-test-refresh-signing-key-thirty-two-bytes");p.setAccessTokenExpiration(expiry);p.setRefreshTokenExpiration(60000);
        return new JwtUtil(p);
    }
    @AfterEach void clear(){SecurityContextHolder.clearContext();}
    @Test void requestVerifiesSignatureOnceAndStillChecksAccountStatus() throws Exception {
        var jwt=spy(jwt(60000));String token=jwt.generateAccessToken(42L,"test@example.invalid",Set.of("ROLE_USER"));
        var users=mock(CustomUserDetailsService.class);var user=new User();user.setId(42L);user.setEmail("test@example.invalid");user.setStatus(UserStatus.ACTIVE);user.setRoles(Set.of(Role.ROLE_USER));
        when(users.loadUserForAccessToken(anyString())).thenReturn(new CustomUserDetails(user));
        var request=new MockHttpServletRequest();request.setRequestURI("/api/v1/users/42");request.addHeader("Authorization","Bearer "+token);
        var chain=mock(FilterChain.class);var response=new MockHttpServletResponse();
        new JwtAuthenticationFilter(jwt,users).doFilter(request,response,chain);
        verify(jwt,times(1)).parseAccessClaims(token);assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
        SecurityContextHolder.clearContext();user.setStatus(UserStatus.INACTIVE);
        var rejected=new MockHttpServletResponse();new JwtAuthenticationFilter(jwt,users).doFilter(request,rejected,mock(FilterChain.class));
        assertThat(rejected.getStatus()).isEqualTo(401);
    }
    @Test void expiredAccessAndRefreshTokensCannotAuthenticateAsAccess() {
        assertThat(jwt(60000).validateAccessToken(jwt(-10000).generateAccessToken(42L,"test@example.invalid",Set.of("ROLE_USER")))).isFalse();
        var jwt=jwt(60000);assertThat(jwt.validateAccessToken(jwt.generateRefreshToken("test@example.invalid"))).isFalse();
    }

    @Test void emailReuseCannotTransferAnOldTokenToADifferentAccount() throws Exception {
        var jwt=jwt(60000);var users=mock(CustomUserDetailsService.class);
        var account=new User();account.setId(43L);account.setEmail("reused@example.invalid");
        account.setStatus(UserStatus.ACTIVE);account.setRoles(Set.of(Role.ROLE_ADMIN));
        when(users.loadUserForAccessToken(anyString())).thenReturn(new CustomUserDetails(account));
        var request=new MockHttpServletRequest("GET","/api/v1/users/43");
        request.addHeader("Authorization","Bearer "+jwt.generateAccessToken(42L,account.getEmail(),Set.of("ROLE_USER")));
        var response=new MockHttpServletResponse();var chain=mock(FilterChain.class);
        new JwtAuthenticationFilter(jwt,users).doFilter(request,response,chain);
        assertThat(response.getStatus()).isEqualTo(401);verifyNoInteractions(chain);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }
    @Test void deletedAccountReturnsUnauthorizedAndBackendOutageReturnsUnavailable() throws Exception {
        var jwt=jwt(60000);var users=mock(CustomUserDetailsService.class);
        var request=new MockHttpServletRequest("GET","/api/v1/users/42");
        request.addHeader("Authorization","Bearer "+jwt.generateAccessToken(42L,"deleted@example.invalid",Set.of("ROLE_USER")));
        when(users.loadUserForAccessToken(anyString())).thenThrow(new org.springframework.security.core.userdetails.UsernameNotFoundException("deleted"));
        var response=new MockHttpServletResponse();new JwtAuthenticationFilter(jwt,users).doFilter(request,response,mock(FilterChain.class));
        assertThat(response.getStatus()).isEqualTo(401);
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("unavailable")).when(users).loadUserForAccessToken(anyString());
        response=new MockHttpServletResponse();new JwtAuthenticationFilter(jwt,users).doFilter(request,response,mock(FilterChain.class));
        assertThat(response.getStatus()).isEqualTo(503);
    }
}
