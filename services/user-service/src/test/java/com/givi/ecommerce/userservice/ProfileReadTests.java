package com.givi.ecommerce.userservice;

import com.givi.ecommerce.userservice.entity.User;
import com.givi.ecommerce.userservice.mapper.UserMapper;
import com.givi.ecommerce.userservice.repository.UserRepository;
import com.givi.ecommerce.userservice.security.userdetails.CustomUserDetails;
import com.givi.ecommerce.userservice.service.impl.UserServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import java.util.List;
import java.util.Optional;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ProfileReadTests {
    private final UserRepository repository = mock(UserRepository.class);
    private final UserServiceImpl service = new UserServiceImpl(repository, new UserMapper(), mock(PasswordEncoder.class));

    @AfterEach void clear() { SecurityContextHolder.clearContext(); }

    @Test void selfProfileReusesThisRequestsAuthenticatedAccountWithoutAnotherSqlRead() {
        User account = new User(); account.setId(42L); account.setEmail("owner@example.invalid");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new CustomUserDetails(account), null, List.of()));
        assertThat(service.getUserById(42L).getEmail()).isEqualTo(account.getEmail());
        verifyNoInteractions(repository);
    }

    @Test void differentAccountIsReadFromRepositoryRatherThanReturningThePrincipal() {
        User owner = new User(); owner.setId(42L);
        User other = new User(); other.setId(43L); other.setEmail("other@example.invalid");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new CustomUserDetails(owner), null, List.of()));
        when(repository.findById(43L)).thenReturn(Optional.of(other));
        assertThat(service.getUserById(43L).getEmail()).isEqualTo(other.getEmail());
        verify(repository).findById(43L);
    }
}
