package com.givi.ecommerce.userservice.auth.service.impl;

import com.givi.ecommerce.userservice.auth.entity.RefreshToken;
import com.givi.ecommerce.userservice.auth.repository.RefreshTokenRepository;
import com.givi.ecommerce.userservice.auth.service.RefreshTokenService;
import com.givi.ecommerce.userservice.entity.User;
import com.givi.ecommerce.userservice.exception.InvalidRefreshTokenException;
import com.givi.ecommerce.userservice.security.jwt.JwtUtil;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

@Service
public class RefreshTokenServiceImpl
        implements RefreshTokenService {

    private final RefreshTokenRepository repository;
    private final JwtUtil jwtUtil;
    private final com.givi.ecommerce.userservice.repository.UserRepository users;

    public RefreshTokenServiceImpl(
            RefreshTokenRepository repository,
            JwtUtil jwtUtil,
            com.givi.ecommerce.userservice.repository.UserRepository users
    ) {
        this.repository = repository;
        this.jwtUtil = jwtUtil;
        this.users = users;
    }

    @Override
    @Transactional
    public RefreshToken createOrReplaceRefreshToken(
            User user
    ) {

        User current=users.findForTokenUpdate(user.getId()).orElseThrow(
                () -> new InvalidRefreshTokenException("User no longer exists"));
        if(current.getStatus()!=com.givi.ecommerce.userservice.enums.UserStatus.ACTIVE
                ||current.getLockedUntil()!=null&&current.getLockedUntil().isAfter(java.time.LocalDateTime.now())
                ||!current.getEmail().equals(user.getEmail()))
            throw new InvalidRefreshTokenException("Account is inactive, locked or changed");

        // Reuse one row per account. DELETE + INSERT takes next-key/gap locks
        // in MySQL and can deadlock even when different users sign in.
        RefreshToken refreshToken = repository.findByUsername(user.getEmail())
                .orElseGet(RefreshToken::new);

        String token =
                jwtUtil.generateRefreshToken(
                        user.getId(),user.getEmail()
                );

        Instant expiry =
                Instant.now().plusSeconds(
                        jwtUtil.getRefreshExpirationSeconds()
                );

        refreshToken.setUsername(
                user.getEmail()
        );

        refreshToken.setToken(token);
        refreshToken.setUserId(user.getId());
        refreshToken.setExpiresAt(expiry);

        return repository.save(refreshToken);
    }

    @Override
    @Transactional
    public RefreshToken validateAndGet(
            String token
    ) {

        if (!jwtUtil.validateRefreshToken(token)) {
            throw new InvalidRefreshTokenException(
                    "Invalid or expired refresh token"
            );
        }

        // Serialize validation and replacement on the same account row. A second
        // refresh must re-read the token after the first rotation commits.
        String username=jwtUtil.getUsernameFromRefreshToken(token);
        Long userId=jwtUtil.getUserIdFromRefreshToken(token);
        if(userId==null)throw new InvalidRefreshTokenException("Legacy refresh token requires a new login");
        User account=users.findForTokenUpdate(userId).orElseThrow(()->new InvalidRefreshTokenException("User no longer exists"));
        if(!username.equals(account.getEmail()))throw new InvalidRefreshTokenException("Account identity changed");
        RefreshToken refreshToken =
                repository.findByToken(token)
                        .orElseThrow(() ->
                                new InvalidRefreshTokenException(
                                        "Refresh token not found"
                                )
                        );

        if(!userId.equals(refreshToken.getUserId()))throw new InvalidRefreshTokenException("Refresh account identity mismatch");
        if (refreshToken
                .getExpiresAt()
                .isBefore(Instant.now())) {

            repository.delete(refreshToken);

            throw new InvalidRefreshTokenException(
                    "Refresh token expired"
            );
        }

        return refreshToken;
    }

    @Override
    @Transactional
    public void deleteByUsername(
            String username
    ) {
        repository.deleteByUsername(username);
    }

    @Override
    @Transactional
    public void deleteByToken(
            String token
    ) {
        repository.deleteByToken(token);
    }
}
