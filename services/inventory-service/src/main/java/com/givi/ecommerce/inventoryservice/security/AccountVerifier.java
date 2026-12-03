package com.givi.ecommerce.inventoryservice.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import java.util.List;

@Component
public class AccountVerifier {
    public record Account(Long id, String email, List<String> roles) {}
    private final RestClient client;
    public AccountVerifier(RestClient.Builder builder, HttpComponentsClientHttpRequestFactory factory,
            @Value("${services.user.base-url:http://localhost:8083}") String url,
            @Value("${security.internal-key:}") String key) {
        client=builder.baseUrl(url).requestFactory(factory).defaultHeader("X-Service-Key",key).build();
    }
    public Account verify(String authorization) {
        Account account=client.get().uri("/internal/auth/introspect")
                .header(HttpHeaders.AUTHORIZATION,authorization).retrieve().body(Account.class);
        if(account==null||account.id()==null||account.id()<=0||account.roles()==null)
            throw new IllegalStateException("Invalid authentication service response");
        return account;
    }
}

