package com.givi.ecommerce.apigateway;

import java.net.ConnectException;
import java.nio.charset.StandardCharsets;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebExceptionHandler;
import reactor.core.publisher.Mono;

/** Preserve transport failure semantics after the route's bounded retry fails. */
@Component
@Order(-2)
public class UpstreamConnectionFailureHandler implements WebExceptionHandler {
    private static final byte[] BODY = "{\"status\":503,\"error\":\"Upstream service unavailable\"}"
            .getBytes(StandardCharsets.UTF_8);

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable error) {
        if (exchange.getResponse().isCommitted() || !isConnectionFailure(error)) {
            return Mono.error(error);
        }
        // HAProxy may retry this response only for GET. POST is never replayed
        // after a sent request; application-generated HTTP 500 is unaffected.
        var response = exchange.getResponse();
        response.setStatusCode(HttpStatus.SERVICE_UNAVAILABLE);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        response.getHeaders().setContentLength(BODY.length);
        return response.writeWith(Mono.just(response.bufferFactory().wrap(BODY)));
    }

    private boolean isConnectionFailure(Throwable error) {
        for (int depth = 0; error != null && depth < 10; depth++) {
            if (error instanceof ConnectException) return true;
            if (error.getCause() == error) break;
            error = error.getCause();
        }
        return false;
    }
}
