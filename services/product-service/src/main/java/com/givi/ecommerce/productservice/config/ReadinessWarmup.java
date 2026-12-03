package com.givi.ecommerce.productservice.config;

import com.givi.ecommerce.productservice.repository.ProductRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;

@Component
@Profile("performance")
public class ReadinessWarmup implements ApplicationRunner {
    private final ProductRepository products;
    private final int port;
    public ReadinessWarmup(ProductRepository products,@Value("${server.port:8081}") int port) { this.products=products;this.port=port; }
    public void run(ApplicationArguments args) throws Exception {
        try(var client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()) {
            warm(client,"/api/v1/products/paged?page=0&size=1&sort=id,asc");
            var first=products.findAll(PageRequest.of(0,1));
            if(!first.isEmpty())warm(client,"/api/v1/products/"+first.getContent().getFirst().getId());
        }
    }
    private void warm(HttpClient client,String path) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(30)).GET().build();
        if(client.send(request,HttpResponse.BodyHandlers.discarding()).statusCode()!=200)throw new IllegalStateException("Catalog read path is not ready");
    }
}
