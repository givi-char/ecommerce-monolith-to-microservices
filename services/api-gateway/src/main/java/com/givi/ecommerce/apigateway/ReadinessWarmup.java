package com.givi.ecommerce.apigateway;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;

@Component
@Profile("performance")
public class ReadinessWarmup implements ApplicationRunner {
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(ReadinessWarmup.class);
    private final int port;
    public ReadinessWarmup(@Value("${server.port:8090}") int port) { this.port=port; }
    public void run(ApplicationArguments args) {
        // Initialize routing/client/serialization before public traffic. A failed
        // catalog dependency must not permanently gate unrelated gateway routes.
        try(var client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()) {
            var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1/products/paged?page=0&size=1&sort=id,asc")).timeout(Duration.ofSeconds(10)).GET().build();
            int status=client.send(request,HttpResponse.BodyHandlers.discarding()).statusCode();
            if(status!=200)log.warn("Gateway warmup dependency returned {}",status);
        } catch(Exception e) {
            if(e instanceof InterruptedException)Thread.currentThread().interrupt();
            log.warn("Gateway warmup deferred: {}",e.getClass().getSimpleName());
        }
    }
}
