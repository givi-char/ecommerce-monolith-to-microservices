package com.givi.ecommerce.inventoryservice.config;

import com.givi.ecommerce.inventoryservice.repository.InventoryRepository;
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
    private final InventoryRepository inventory;
    private final int port;
    public ReadinessWarmup(InventoryRepository inventory,@Value("${server.port:8082}") int port) { this.inventory=inventory;this.port=port; }
    public void run(ApplicationArguments args) throws Exception {
        var first=inventory.findAll(PageRequest.of(0,1));
        if(first.isEmpty())return;
        try(var client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()) {
            var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1/inventory/"+first.getContent().getFirst().getProductId())).timeout(Duration.ofSeconds(30)).GET().build();
            if(client.send(request,HttpResponse.BodyHandlers.discarding()).statusCode()!=200)throw new IllegalStateException("Inventory read path is not ready");
        }
    }
}
