package com.givi.ecommerce.userservice;

import com.givi.ecommerce.userservice.config.ReadinessWarmup;
import com.givi.ecommerce.userservice.repository.UserRepository;
import com.givi.ecommerce.userservice.security.jwt.JwtUtil;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import com.givi.ecommerce.userservice.entity.User;
import com.givi.ecommerce.userservice.enums.Role;
import com.givi.ecommerce.userservice.enums.UserStatus;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class ReadinessWarmupTests {
    @Test void brokenPasswordEncoderPreventsAcceptingTraffic() {
        var users=mock(UserRepository.class);
        var passwords=mock(PasswordEncoder.class);
        when(passwords.encode(any())).thenReturn("hash");
        when(passwords.matches(any(),any())).thenReturn(false);
        var warmup=new ReadinessWarmup(users,mock(JwtUtil.class),passwords,new MockEnvironment());
        assertThatThrownBy(()->warmup.run(null)).isInstanceOf(IllegalStateException.class)
                .hasMessage("Password encoder readiness check failed");
    }

    @Test void successfulProfileIsReadBeforeReadinessWithoutChangingTheAccount() throws Exception {
        verifyProfileWarmup(200);
    }

    @Test void unavailableAuthenticatedProfilePreventsReadiness() throws Exception {
        verifyProfileWarmup(503);
    }

    @Test void emptyDatabaseDoesNotRequireAnInventedAccount() {
        var users=mock(UserRepository.class);
        when(users.findByStatus(eq(UserStatus.ACTIVE),any())).thenReturn(Page.empty());
        var passwords=mock(PasswordEncoder.class);
        when(passwords.matches(any(),any())).thenReturn(true);
        new ReadinessWarmup(users,mock(JwtUtil.class),passwords,new MockEnvironment()).run(null);
        verify(users,never()).save(any());
    }

    private void verifyProfileWarmup(int responseStatus) throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var calls=new AtomicInteger();
        server.createContext("/api/v1/users/42",exchange->{
            if(!exchange.getRequestMethod().equals("GET")||!"Bearer loopback-only-test-token".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                exchange.sendResponseHeaders(401,-1);
            } else {calls.incrementAndGet();exchange.sendResponseHeaders(responseStatus,-1);}
            exchange.close();
        });
        server.start();
        try {
            var users=mock(UserRepository.class);
            var account=new User();account.setId(42L);account.setEmail("warmup@example.invalid");account.setRoles(Set.of(Role.ROLE_USER));
            when(users.findByStatus(eq(UserStatus.ACTIVE),any())).thenReturn(new PageImpl<>(List.of(account)));
            var jwt=mock(JwtUtil.class);
            when(jwt.generateAccessToken(eq(42L),eq(account.getEmail()),any())).thenReturn("loopback-only-test-token");
            var passwords=mock(PasswordEncoder.class);
            when(passwords.matches(any(),any())).thenReturn(true);
            var environment=new MockEnvironment().withProperty("local.server.port",String.valueOf(server.getAddress().getPort()));
            var warmup=new ReadinessWarmup(users,jwt,passwords,environment);
            if(responseStatus==200) {
                warmup.run(null);assertThat(calls.get()).isEqualTo(2);
            } else {
                assertThatThrownBy(()->warmup.run(null)).isInstanceOf(IllegalStateException.class)
                        .hasMessage("Authenticated profile readiness check failed (HTTP 503)");
                assertThat(calls.get()).isEqualTo(1);
            }
            verify(users,never()).save(any());verify(users,never()).delete(any());
        } finally {server.stop(0);}
    }
}
