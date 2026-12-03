package com.givi.ecommerce.userservice;

import com.givi.ecommerce.userservice.entity.User;
import com.givi.ecommerce.userservice.enums.*;
import com.givi.ecommerce.userservice.repository.UserRepository;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import java.util.HashSet;
import java.util.Set;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:user-queries;MODE=MySQL;DB_CLOSE_DELAY=-1","spring.datasource.driver-class-name=org.h2.Driver","spring.datasource.username=sa","spring.datasource.password=","spring.jpa.hibernate.ddl-auto=create-drop","spring.jpa.open-in-view=false","spring.jpa.properties.hibernate.generate_statistics=true","config.jwt.access-secret=unit-test-access-key-at-least-thirty-two-bytes","config.jwt.refresh-secret=unit-test-refresh-key-at-least-thirty-two-bytes"})
class UserQueryTests {
    @Autowired UserRepository users;
    @Autowired EntityManagerFactory factory;
    @Autowired com.givi.ecommerce.userservice.auth.service.RefreshTokenService refresh;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired com.givi.ecommerce.userservice.auth.service.AuthService auth;
    @Autowired com.givi.ecommerce.userservice.auth.service.LoginStateService loginState;
    @Autowired com.givi.ecommerce.userservice.security.userdetails.CustomUserDetailsService details;
    @Test void tokenSnapshotPreservesSelfProfileWithoutLoadingPasswordOrOrmEntities() {
        var user=account("token-snapshot@example.invalid");
        user.setFullName("Snapshot Name");user.setPhone("5550001");
        user.setSellerStatus(SellerStatus.REQUESTED);user.setPasswordHash("not-used-by-jwt");
        user.getRoles().add(Role.ROLE_SELLER);user=users.saveAndFlush(user);
        var stats=factory.unwrap(SessionFactory.class).getStatistics();stats.clear();
        var snapshot=details.loadUserForAccessToken(user.getEmail());
        assertThat(stats.getPrepareStatementCount()).isZero();
        var mapper=new com.givi.ecommerce.userservice.mapper.UserMapper();
        assertThat(mapper.toResponse(snapshot.getUser())).usingRecursiveComparison().isEqualTo(mapper.toResponse(user));
        assertThat(snapshot.getPassword()).isNull();
        assertThat(details.loadUserByUsername(user.getEmail()).getPassword()).isEqualTo("not-used-by-jwt");
    }
    @Test void tokenSnapshotImmediatelyObservesDeactivationAndAccountLock() {
        var user=account("token-status@example.invalid");
        assertThat(details.loadUserForAccessToken(user.getEmail()).isEnabled()).isTrue();
        jdbc.update("UPDATE users SET status='INACTIVE' WHERE id=?",user.getId());
        assertThat(details.loadUserForAccessToken(user.getEmail()).isEnabled()).isFalse();
        jdbc.update("UPDATE users SET status='ACTIVE',locked_until=? WHERE id=?",java.time.LocalDateTime.now().plusHours(1),user.getId());
        assertThat(details.loadUserForAccessToken(user.getEmail()).isAccountNonLocked()).isFalse();
        jdbc.update("UPDATE users SET locked_until=NULL WHERE id=?",user.getId());
        assertThat(details.loadUserForAccessToken(user.getEmail()).isAccountNonLocked()).isTrue();
    }
    @Test void tokenSnapshotSeesRoleChangesAndDoesNotReuseDeletedAccountIdentity() {
        var user=account("token-roles@example.invalid");
        assertThat(details.loadUserForAccessToken(user.getEmail()).getUser().getRoles()).containsExactly(Role.ROLE_USER);
        jdbc.update("DELETE FROM user_roles WHERE user_id=?",user.getId());
        jdbc.update("INSERT INTO user_roles(user_id,role) VALUES (?,?)",user.getId(),"ROLE_ADMIN");
        assertThat(details.loadUserForAccessToken(user.getEmail()).getUser().getRoles()).containsExactly(Role.ROLE_ADMIN);
        users.deleteById(user.getId());
        var replacement=account(user.getEmail());
        assertThat(details.loadUserForAccessToken(user.getEmail()).getUser().getId())
                .isEqualTo(replacement.getId()).isNotEqualTo(user.getId());
    }
    @Test void tokenSnapshotRejectsMissingAccountAndTreatsEmailAsAParameter() {
        account("token-existing@example.invalid");
        org.assertj.core.api.Assertions.assertThatThrownBy(()->details.loadUserForAccessToken("missing@example.invalid"))
                .isInstanceOf(org.springframework.security.core.userdetails.UsernameNotFoundException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(()->details.loadUserForAccessToken("' OR '1'='1"))
                .isInstanceOf(org.springframework.security.core.userdetails.UsernameNotFoundException.class);
    }
    private User account(String email){
        var user=new User();user.setEmail(email);user.setFullName("Concurrent Test");
        user.setProvider(AuthProvider.LOCAL);user.setStatus(UserStatus.ACTIVE);user.setSellerStatus(SellerStatus.NOT_A_SELLER);user.setRoles(new HashSet<>(Set.of(Role.ROLE_USER)));
        return users.save(user);
    }
    @Test void simultaneousRefreshReplayAllowsOnlyOneRotation() throws Exception {
        var user=account("refresh-race@example.invalid");String token=refresh.createOrReplaceRefreshToken(user).getToken();
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(8)){
            var start=new java.util.concurrent.CountDownLatch(1);
            var calls=java.util.stream.IntStream.range(0,8).mapToObj(i->pool.submit(()->{start.await();try{auth.refresh(token);return true;}
                catch(com.givi.ecommerce.userservice.exception.InvalidRefreshTokenException expected){return false;}})).toList();
            start.countDown();int successful=0;for(var call:calls)if(call.get())successful++;
            assertThat(successful).isEqualTo(1);
        }
    }
    @Test void concurrentFailedLoginsAreNotLostAndSuccessCannotReactivateAnAccount() throws Exception {
        var user=account("attempt-race@example.invalid");
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(8)){
            var calls=java.util.stream.IntStream.range(0,8).mapToObj(i->pool.submit(()->loginState.failed(user.getId()))).toList();
            for(var call:calls)call.get();
        }
        var locked=users.findById(user.getId()).orElseThrow();assertThat(locked.getFailedLoginAttempts()).isEqualTo(8);
        assertThat(locked.getLockedUntil()).isAfter(java.time.LocalDateTime.now());assertThat(loginState.succeeded(user.getId())).isFalse();
        jdbc.update("UPDATE users SET status='INACTIVE',locked_until=NULL WHERE id=?",user.getId());
        assertThat(loginState.succeeded(user.getId())).isFalse();assertThat(users.findById(user.getId()).orElseThrow().getStatus()).isEqualTo(UserStatus.INACTIVE);
    }
    @Test void simultaneousLoginsKeepOneRefreshTokenWithoutUniqueKeyFailures() throws Exception {
        var user=new User();user.setEmail("concurrent@example.invalid");user.setFullName("Concurrent Test");
        user.setProvider(AuthProvider.LOCAL);user.setStatus(UserStatus.ACTIVE);user.setSellerStatus(SellerStatus.NOT_A_SELLER);user.setRoles(new HashSet<>(Set.of(Role.ROLE_USER)));
        User saved=users.save(user);
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(8)) {
            var calls=java.util.stream.IntStream.range(0,8).mapToObj(i->pool.submit(()->refresh.createOrReplaceRefreshToken(saved))).toList();
            var tokens=new java.util.HashSet<String>();for(var call:calls)tokens.add(call.get().getToken());
            assertThat(tokens).hasSize(8);
        }
        assertThat(jdbc.queryForObject("select count(*) from refresh_tokens where username=?",Long.class,saved.getEmail())).isEqualTo(1L);
    }
    @Test void accountAndRolesLoadInOneSqlStatementUsingReusableQueries() {
        var user=new User();user.setEmail("query@example.invalid");user.setFullName("Query Test");
        user.setProvider(AuthProvider.LOCAL);user.setStatus(UserStatus.ACTIVE);user.setSellerStatus(SellerStatus.NOT_A_SELLER);
        user.setRoles(new HashSet<>(Set.of(Role.ROLE_USER,Role.ROLE_ADMIN)));
        user=users.save(user);Long id=user.getId();
        users.findByEmail("query@example.invalid").orElseThrow();users.findById(id).orElseThrow();
        var stats=factory.unwrap(SessionFactory.class).getStatistics();stats.clear();
        for(int i=0;i<10;i++) {
            assertThat(users.findByEmail("query@example.invalid").orElseThrow().getRoles()).containsExactlyInAnyOrder(Role.ROLE_USER,Role.ROLE_ADMIN);
            assertThat(users.findById(id).orElseThrow().getRoles()).hasSize(2);
        }
        assertThat(stats.getPrepareStatementCount()).isEqualTo(20);
        assertThat(stats.getQueryPlanCacheHitCount()).isGreaterThan(0);
    }
}
