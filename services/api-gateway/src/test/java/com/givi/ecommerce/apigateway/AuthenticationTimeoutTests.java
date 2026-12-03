package com.givi.ecommerce.apigateway;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import reactor.netty.http.server.HttpServer;
import static org.assertj.core.api.Assertions.assertThat;

class AuthenticationTimeoutTests {
    @Test void registrationAndCheckoutCanFinishBeyondReadTimeoutWithoutRepeatingPosts() {
        var requests=new AtomicInteger();
        var upstream=HttpServer.create().host("127.0.0.1").port(0).handle((request,response)->{
                    requests.incrementAndGet();
                    return request.receive().then(Mono.delay(Duration.ofMillis(5300)))
                            .then(Mono.defer(()->response.status(201)
                                    .header("Content-Type","application/json")
                                    .sendString(Mono.just("{\"id\":42}")).then()));
                }).bindNow();
        try(var app=new SpringApplicationBuilder(ApiGatewayApplication.class).profiles("performance")
                .run("--server.port=0","--management.server.port=0",
                        "--USER_SERVICE_URL=http://127.0.0.1:"+upstream.port(),
                        "--ORDER_SERVICE_URL=http://127.0.0.1:"+upstream.port())) {
            int port=app.getEnvironment().getRequiredProperty("local.server.port",Integer.class);
            var client=WebTestClient.bindToServer().baseUrl("http://127.0.0.1:"+port)
                    .responseTimeout(Duration.ofSeconds(12)).build();
            client.post().uri("/api/v1/auth/register").bodyValue("{}")
                    .exchange().expectStatus().isCreated().expectBody().jsonPath("$.id").isEqualTo(42);
            client.post().uri("/api/v1/orders").header("Idempotency-Key","test-checkout-key").bodyValue("{}")
                    .exchange().expectStatus().isCreated().expectBody().jsonPath("$.id").isEqualTo(42);
            assertThat(requests.get()).isEqualTo(2);
        } finally { upstream.disposeNow(); }
    }
}
