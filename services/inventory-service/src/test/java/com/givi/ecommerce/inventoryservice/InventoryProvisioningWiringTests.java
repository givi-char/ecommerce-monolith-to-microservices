package com.givi.ecommerce.inventoryservice;

import com.givi.ecommerce.inventoryservice.repository.InventoryRepository;
import com.givi.ecommerce.inventoryservice.service.InventoryProvisioner;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:provisioning-wiring;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver","spring.datasource.username=sa",
        "spring.datasource.password=","spring.jpa.hibernate.ddl-auto=create-drop"})
class InventoryProvisioningWiringTests {
    private static final AtomicReference<String> requested=new AtomicReference<>();
    private static final HttpServer catalog=startCatalog();
    private static HttpServer startCatalog(){
        try {
            var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/",exchange->{
                requested.set(exchange.getRequestURI().toString());
                exchange.sendResponseHeaders(exchange.getRequestURI().getPath().endsWith("9002")?404:200,-1);
                exchange.close();
            });server.start();return server;
        }catch(java.io.IOException e){throw new IllegalStateException(e);}
    }
    @DynamicPropertySource static void productEndpoint(DynamicPropertyRegistry properties){
        properties.add("PRODUCT_SERVICE_URL",()->"http://127.0.0.1:"+catalog.getAddress().getPort());
    }
    @AfterAll static void stopCatalog(){catalog.stop(0);}
    @Autowired InventoryProvisioner provisioner;
    @Autowired InventoryRepository inventory;

    @Test void configuredProductEndpointIsUsedByTheRealProvisioningBean(){
        assertThat(provisioner.provision(9001L).getQuantity()).isZero();
        assertThat(requested.get()).isEqualTo("/api/v1/products/9001?fresh=true");
        assertThat(inventory.existsByProductId(9001L)).isTrue();
    }
    @Test void missingProductDoesNotCreateStock(){
        assertThatThrownBy(()->provisioner.provision(9002L)).isInstanceOfSatisfying(ResponseStatusException.class,
                error->assertThat(error.getStatusCode().value()).isEqualTo(404));
        assertThat(inventory.existsByProductId(9002L)).isFalse();
    }
}
