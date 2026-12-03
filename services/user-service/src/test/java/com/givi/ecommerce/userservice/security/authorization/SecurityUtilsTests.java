package com.givi.ecommerce.userservice.security.authorization;

import com.givi.ecommerce.userservice.entity.User;
import com.givi.ecommerce.userservice.repository.UserRepository;
import com.givi.ecommerce.userservice.security.userdetails.CustomUserDetails;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class SecurityUtilsTests {
    @AfterEach void clear() { SecurityContextHolder.clearContext(); }

    @Test void authenticatedOwnerCheckUsesAlreadyVerifiedPrincipalWithoutSql() {
        var repository = mock(UserRepository.class);
        var user = new User(); user.setId(42L);
        var principal = new CustomUserDetails(user);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        var utils = new SecurityUtils(repository);
        assertThat(utils.isUserId(42L)).isTrue();
        assertThat(utils.isUserId(43L)).isFalse();
        assertThat(utils.isUserId(null)).isFalse();
        verifyNoInteractions(repository);
    }

    @Test void unauthenticatedPrincipalCannotPassOwnershipCheck() {
        var repository = mock(UserRepository.class);
        assertThat(new SecurityUtils(repository).isUserId(42L)).isFalse();
        verifyNoInteractions(repository);
    }
}
