package com.givi.ecommerce.apigateway;

import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.server.*;
import reactor.core.publisher.Mono;

@Component @Order(-100)
public class ResponseSecurityHeaders implements WebFilter {
    @Override public Mono<Void> filter(ServerWebExchange exchange,WebFilterChain chain){
        var headers=exchange.getResponse().getHeaders();
        headers.set("Content-Security-Policy","default-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'");
        headers.set("X-Content-Type-Options","nosniff");headers.set("X-Frame-Options","DENY");
        headers.set("Referrer-Policy","no-referrer");
        return chain.filter(exchange);
    }
}
