package com.givi.ecommerce.apigateway;

import java.net.ConnectException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import static org.assertj.core.api.Assertions.*;

class UpstreamConnectionFailureHandlerTests {
    private final UpstreamConnectionFailureHandler handler = new UpstreamConnectionFailureHandler();

    @Test void wrappedUpstreamConnectionRefusalReturnsUnavailableRatherThanInternalError() {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/products/1"));
        handler.handle(exchange, new IllegalStateException(new ConnectException("refused"))).block();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(exchange.getResponse().getBodyAsString().block()).contains("\"status\":503");
    }

    @Test void applicationFailuresAreNotConvertedToARetryableResponse() {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/products/1"));
        var error = new IllegalStateException("application defect");
        assertThatThrownBy(() -> handler.handle(exchange, error).block()).isSameAs(error);
        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }

    @Test void postGetsUnavailableWithoutChangingTheGetOnlyRetryPolicy() {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/api/v1/orders"));
        handler.handle(exchange, new ConnectException("refused")).block();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test void anAlreadyCommittedResponseIsNotRewritten() {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/products/1"));
        exchange.getResponse().setStatusCode(HttpStatus.OK);
        exchange.getResponse().setComplete().block();
        assertThatThrownBy(() -> handler.handle(exchange, new ConnectException("refused")).block())
                .hasRootCauseInstanceOf(ConnectException.class);
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.OK);
    }
}
