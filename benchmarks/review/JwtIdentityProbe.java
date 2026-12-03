import com.givi.ecommerce.userservice.config.properties.JwtProperties;
import com.givi.ecommerce.userservice.entity.User;
import com.givi.ecommerce.userservice.enums.Role;
import com.givi.ecommerce.userservice.enums.UserStatus;
import com.givi.ecommerce.userservice.security.jwt.JwtAuthenticationFilter;
import com.givi.ecommerce.userservice.security.jwt.JwtUtil;
import com.givi.ecommerce.userservice.security.userdetails.CustomUserDetails;
import com.givi.ecommerce.userservice.security.userdetails.CustomUserDetailsService;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import java.util.Set;

// Verifies the remediated filter with synthetic accounts, no database or server.
class JwtIdentityProbe {
    public static void main(String[] args) throws Exception {
        var properties = new JwtProperties();
        properties.setAccessSecret("audit-access-key-only-at-least-thirty-two-bytes");
        properties.setRefreshSecret("audit-refresh-key-only-at-least-thirty-two-bytes");
        properties.setAccessTokenExpiration(60000);
        properties.setRefreshTokenExpiration(60000);
        var jwt = new JwtUtil(properties);
        var current = new User(); current.setId(202L);
        current.setEmail("reused@example.invalid");
        current.setStatus(UserStatus.ACTIVE); current.setRoles(Set.of(Role.ROLE_USER));
        var details = new CustomUserDetailsService(null) {
            @Override public UserDetails loadUserByUsername(String username) {
                return new CustomUserDetails(current);
            }
        };
        var token = jwt.generateAccessToken(101L, current.getEmail(), Set.of("ROLE_USER"));
        var request = new MockHttpServletRequest("GET", "/api/v1/users/202");
        request.addHeader("Authorization", "Bearer " + token);
        var response = new MockHttpServletResponse();
        boolean[] reached = {false};
        try {
            new JwtAuthenticationFilter(jwt, details).doFilter(request, response, (q,s) -> reached[0] = true);
            var auth = SecurityContextHolder.getContext().getAuthentication();
            Long accepted = auth != null && auth.getPrincipal() instanceof CustomUserDetails principal
                    ? principal.getUser().getId() : null;
            System.out.println("tokenUserId=101 currentAccountId=202 acceptedPrincipalId=" + accepted
                    + " downstreamReached=" + reached[0] + " responseStatus=" + response.getStatus());
            if (accepted != null || reached[0] || response.getStatus()!=401)
                throw new IllegalStateException("Identity transfer was not rejected");
        } finally { SecurityContextHolder.clearContext(); }

        var missing = new CustomUserDetailsService(null) {
            @Override public UserDetails loadUserByUsername(String username) {
                throw new UsernameNotFoundException("Synthetic deleted account");
            }
        };
        try {
            var rejected=new MockHttpServletResponse();
            new JwtAuthenticationFilter(jwt, missing).doFilter(request,rejected,(q,s) -> {throw new IllegalStateException("Deleted account authenticated");});
            if(rejected.getStatus()!=401)throw new IllegalStateException("Deleted account did not return 401");
            System.out.println("deletedAccount=rejected with 401");
        } finally { SecurityContextHolder.clearContext(); }
    }
}
