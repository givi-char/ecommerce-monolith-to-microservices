package com.givi.ecommerce.userservice.auth.repository;

import com.givi.ecommerce.userservice.auth.entity.RefreshToken;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

public interface RefreshTokenRepository
        extends JpaRepository<RefreshToken, Long> {

    Optional<RefreshToken> findByToken(String token);

    Optional<RefreshToken> findByUsername(String username);

    @Modifying
    @Query("""
            DELETE FROM RefreshToken r
            WHERE r.username = :username
            """)
    void deleteByUsername(String username);

    @Modifying
    @Query("""
            DELETE FROM RefreshToken r
            WHERE r.token = :token
            """)
    void deleteByToken(String token);
}
