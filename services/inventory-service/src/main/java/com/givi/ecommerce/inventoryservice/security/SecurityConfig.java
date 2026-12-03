package com.givi.ecommerce.inventoryservice.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {
    @Bean @Order(0)
    SecurityFilterChain monitoring(HttpSecurity http,@Value("${management.server.port:-1}") int port) throws Exception {
        return http.securityMatcher(request->request.getLocalPort()==port)
                .authorizeHttpRequests(a->a.anyRequest().permitAll()).csrf(c->c.disable()).build();
    }
    @Bean SecurityFilterChain api(HttpSecurity http,ServiceAuthenticationFilter filter) throws Exception {
        return http.csrf(c->c.disable()).sessionManagement(s->s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a->a.requestMatchers("/error","/actuator/health","/actuator/info").permitAll()
                        .requestMatchers(HttpMethod.GET,"/api/v1/**").permitAll()
                        .anyRequest().hasAnyRole("ADMIN","SERVICE"))
                .exceptionHandling(e->e.authenticationEntryPoint((q,s,x)->s.setStatus(401))
                        .accessDeniedHandler((q,s,x)->s.setStatus(403)))
                .addFilterBefore(filter,UsernamePasswordAuthenticationFilter.class).build();
    }
}

