package com.givi.ecommerce.inventoryservice.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

@Component
public class ServiceAuthenticationFilter extends OncePerRequestFilter {
    private final AccountVerifier accounts;
    private final String internalKey;
    private final int managementPort;
    public ServiceAuthenticationFilter(AccountVerifier accounts,
            @Value("${security.internal-key:}") String internalKey,
            @Value("${management.server.port:-1}") int managementPort) {
        this.accounts=accounts;this.internalKey=internalKey;this.managementPort=managementPort;
    }
    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        return request.getLocalPort()==managementPort || request.getRequestURI().equals("/error");
    }
    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,
            FilterChain chain) throws ServletException,IOException {
        String supplied=request.getHeader("X-Service-Key");
        AccountVerifier.Account account=null;
        if(supplied!=null) {
            if(internalKey.length()<32||!MessageDigest.isEqual(internalKey.getBytes(StandardCharsets.UTF_8),supplied.getBytes(StandardCharsets.UTF_8))) {
                reject(response,401);return;
            }
            account=new AccountVerifier.Account(0L,"internal-service",List.of("ROLE_SERVICE"));
        } else {
            String bearer=request.getHeader("Authorization");
            if(bearer!=null) {
                if(!bearer.startsWith("Bearer ")) {reject(response,401);return;}
                try { account=accounts.verify(bearer); }
                catch(RestClientResponseException exception) {reject(response,exception.getStatusCode().value()==401?401:503);return;}
                catch(RuntimeException exception) {reject(response,503);return;}
            }
        }
        if(account!=null) SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(account,null,account.roles().stream().map(SimpleGrantedAuthority::new).toList()));
        chain.doFilter(request,response);
    }
    private void reject(HttpServletResponse response,int status) throws IOException {
        response.setStatus(status);response.setContentType("application/json");
        response.getWriter().write("{\"status\":"+status+"}");
    }
}

