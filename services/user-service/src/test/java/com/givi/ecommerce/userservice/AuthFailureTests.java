package com.givi.ecommerce.userservice;

import com.givi.ecommerce.userservice.auth.dto.LoginRequest;
import com.givi.ecommerce.userservice.auth.service.RefreshTokenService;
import com.givi.ecommerce.userservice.auth.service.impl.AuthServiceImpl;
import com.givi.ecommerce.userservice.config.properties.SecurityProperties;
import com.givi.ecommerce.userservice.entity.User;
import com.givi.ecommerce.userservice.repository.UserRepository;
import com.givi.ecommerce.userservice.security.jwt.JwtUtil;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.*;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;
import java.util.Optional;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AuthFailureTests {
    private final UserRepository users=mock(UserRepository.class);
    private final AuthenticationManager manager=mock(AuthenticationManager.class);
    private final SecurityProperties properties=mock(SecurityProperties.class);
    private final com.givi.ecommerce.userservice.auth.service.LoginStateService loginState=mock(com.givi.ecommerce.userservice.auth.service.LoginStateService.class);
    private final AuthServiceImpl auth=new AuthServiceImpl(users,mock(PasswordEncoder.class),manager,mock(JwtUtil.class),mock(RefreshTokenService.class),properties,loginState);
    private LoginRequest seed() {
        var user=new User();user.setId(42L);user.setEmail("test@example.invalid");user.setFailedLoginAttempts(0);
        when(users.findByEmail(user.getEmail())).thenReturn(Optional.of(user));
        when(properties.getMaxFailedAttempts()).thenReturn(5);
        var request=new LoginRequest();request.setEmail(user.getEmail());request.setPassword("Correct!123");return request;
    }
    @Test void backendFailureDoesNotCountAsWrongPasswordOrLockAccount() {
        var request=seed();when(manager.authenticate(any())).thenThrow(new InternalAuthenticationServiceException("database unavailable"));
        assertThatThrownBy(()->auth.login(request)).isInstanceOfSatisfying(ResponseStatusException.class,e->assertThat(e.getStatusCode().value()).isEqualTo(503));
        verify(users,never()).save(any());
        assertThat(users.findByEmail(request.getEmail()).orElseThrow().getFailedLoginAttempts()).isZero();
    }
    @Test void genuinelyWrongPasswordStillCountsTowardLockout() {
        var request=seed();when(manager.authenticate(any())).thenThrow(new BadCredentialsException("wrong password"));
        assertThatThrownBy(()->auth.login(request)).isInstanceOf(com.givi.ecommerce.userservice.exception.InvalidCredentialsException.class);
        verify(loginState).failed(42L);verify(users,never()).save(any());
    }
}
