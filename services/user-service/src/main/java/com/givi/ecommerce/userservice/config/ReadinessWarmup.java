package com.givi.ecommerce.userservice.config;

import com.givi.ecommerce.userservice.repository.UserRepository;
import com.givi.ecommerce.userservice.security.jwt.JwtUtil;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.security.crypto.password.PasswordEncoder;
import java.util.List;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDateTime;
import org.springframework.core.env.Environment;
import org.springframework.data.domain.PageRequest;
import com.givi.ecommerce.userservice.enums.UserStatus;

@Component
@Profile("performance")
public class ReadinessWarmup implements ApplicationRunner {
    private final UserRepository users;
    private final JwtUtil jwt;
    private final PasswordEncoder passwords;
    private final Environment environment;
    public ReadinessWarmup(UserRepository users, JwtUtil jwt, PasswordEncoder passwords, Environment environment) {
        this.users=users;this.jwt=jwt;this.passwords=passwords;this.environment=environment;
    }
    public void run(ApplicationArguments args) {
        // Compile the bounded read/query and signature paths before readiness.
        // No existing account is changed and this synthetic token is not exposed.
        jwt.parseAccessClaims(jwt.generateAccessToken(-1L,"__readiness__@example.invalid",List.of("ROLE_USER")));
        users.findByEmail("__readiness__@example.invalid");
        users.findById(-1L);
        // Registration uses a different query and BCrypt/SecureRandom path from
        // token verification. Complete their first-use work before accepting traffic.
        users.existsByEmail("__readiness__@example.invalid");
        String sample="Readiness!Only42";
        if(!passwords.matches(sample,passwords.encode(sample))) {
            throw new IllegalStateException("Password encoder readiness check failed");
        }
        // Empty-result queries do not initialize the successful authenticated
        // HTTP path (method security, principal mapping and JSON serialization).
        // Read one existing active account without changing it or issuing a
        // refresh token. The short-lived credential stays inside this process
        // and its loopback request; response bodies and credentials aren't logged.
        var candidates=users.findByStatus(UserStatus.ACTIVE,PageRequest.of(0,1));
        if(candidates.isEmpty())return;
        var account=candidates.getContent().getFirst();
        if(account.getLockedUntil()!=null&&account.getLockedUntil().isAfter(LocalDateTime.now()))return;
        int port=environment.getProperty("local.server.port",Integer.class,
                environment.getProperty("server.port",Integer.class,8083));
        String token=jwt.generateAccessToken(account.getId(),account.getEmail(),account.getRoles().stream().map(Enum::name).toList());
        try(var client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()) {
            var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1/users/"+account.getId()))
                    .timeout(Duration.ofSeconds(10)).header("Authorization","Bearer "+token).GET().build();
            for(int i=0;i<2;i++) {
                int status=client.send(request,HttpResponse.BodyHandlers.discarding()).statusCode();
                if(status!=200)throw new IllegalStateException("Authenticated profile readiness check failed (HTTP "+status+")");
            }
            String internalKey=environment.getProperty("security.internal-key","");
            if(internalKey.length()>=32) {
                var introspection=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/internal/auth/introspect"))
                        .timeout(Duration.ofSeconds(10)).header("Authorization","Bearer "+token)
                        .header("X-Service-Key",internalKey).GET().build();
                int status=client.send(introspection,HttpResponse.BodyHandlers.discarding()).statusCode();
                if(status!=200)throw new IllegalStateException("Internal authentication readiness check failed (HTTP "+status+")");
            }
        } catch(InterruptedException e) {
            Thread.currentThread().interrupt();throw new IllegalStateException("Profile readiness check interrupted",e);
        } catch(java.io.IOException e) {
            throw new IllegalStateException("Profile readiness HTTP check failed",e);
        }
    }
}
