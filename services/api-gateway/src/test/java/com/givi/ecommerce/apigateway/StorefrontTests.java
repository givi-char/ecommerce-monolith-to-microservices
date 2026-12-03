package com.givi.ecommerce.apigateway;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import static org.assertj.core.api.Assertions.assertThat;

class StorefrontTests {
    @Test void storefrontAndAssetsAreServedWithSecurityHeaders(){
        var client=WebTestClient.bindToController(new StorefrontController()).webFilter(new ResponseSecurityHeaders()).build();
        var body=client.get().uri("/").exchange().expectStatus().isOk().expectHeader().contentTypeCompatibleWith(MediaType.TEXT_HTML)
                .expectHeader().valueEquals("X-Content-Type-Options","nosniff")
                .expectHeader().value("Content-Security-Policy",value->assertThat(value).contains("default-src 'self'"))
                .expectBody(String.class).returnResult().getResponseBody();
        assertThat(body).contains("Microservice Shop","/shop.js","id=\"checkout\"");
        client.get().uri("/shop.js").exchange().expectStatus().isOk().expectHeader().contentTypeCompatibleWith("application/javascript");
        client.get().uri("/shop.css").exchange().expectStatus().isOk().expectHeader().contentTypeCompatibleWith("text/css");
    }
}
