package com.givi.ecommerce.userservice.security.userdetails;

import com.givi.ecommerce.userservice.entity.User;
import com.givi.ecommerce.userservice.repository.UserRepository;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.dao.DataRetrievalFailureException;
import com.givi.ecommerce.userservice.enums.*;

@Service
public class CustomUserDetailsService implements UserDetailsService {

    private final UserRepository userRepository;
    private final JdbcTemplate jdbc;

    public CustomUserDetailsService(
            UserRepository userRepository, JdbcTemplate jdbc
    ) {
        this.userRepository = userRepository;
        this.jdbc = jdbc;
    }

    /** Fresh, single-statement authentication/profile snapshot, never cached.
     * Password login keeps the repository path below. JWT requests do not need
     * password hashes, ORM entity tracking or lazy relationships.
     */
    public CustomUserDetails loadUserForAccessToken(String email) {
        return jdbc.query("""
                SELECT u.id,u.email,u.full_name,u.phone,u.status,u.auth_provider,
                       u.seller_status,u.locked_until,r.role
                FROM users u LEFT JOIN user_roles r ON r.user_id=u.id
                WHERE u.email=?
                """, (ResultSetExtractor<CustomUserDetails>) rows -> {
            if (!rows.next()) throw new UsernameNotFoundException("Account no longer exists");
            var user = new User();
            user.setId(rows.getLong("id")); user.setEmail(rows.getString("email"));
            user.setFullName(rows.getString("full_name")); user.setPhone(rows.getString("phone"));
            user.setStatus(storedEnum(UserStatus.class, rows.getString("status")));
            user.setProvider(storedEnum(AuthProvider.class, rows.getString("auth_provider")));
            user.setSellerStatus(storedEnum(SellerStatus.class, rows.getString("seller_status")));
            user.setLockedUntil(rows.getObject("locked_until", java.time.LocalDateTime.class));
            do {
                String role = rows.getString("role");
                if (role != null) user.getRoles().add(storedEnum(Role.class, role));
            } while (rows.next());
            return new CustomUserDetails(user);
        }, email);
    }

    private static <T extends Enum<T>> T storedEnum(Class<T> type, String value) {
        if (value == null) return null;
        try { return Enum.valueOf(type, value); }
        catch (IllegalArgumentException invalid) {
            throw new DataRetrievalFailureException("Invalid stored authentication state", invalid);
        }
    }

    @Override
    public UserDetails loadUserByUsername(
            String username
    ) throws UsernameNotFoundException {

        User user = userRepository
                .findByEmail(username)
                .orElseThrow(() ->
                        new UsernameNotFoundException(
                                "User not found with email: " + username
                        )
                );

        return new CustomUserDetails(user);
    }
}
