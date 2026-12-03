package com.givi.ecommerce.inventoryservice;

import com.givi.ecommerce.inventoryservice.entity.Inventory;
import com.givi.ecommerce.inventoryservice.repository.InventoryRepository;
import com.givi.ecommerce.inventoryservice.service.InventoryOperationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:operations;MODE=MySQL;DB_CLOSE_DELAY=-1","spring.datasource.driver-class-name=org.h2.Driver","spring.datasource.username=sa","spring.datasource.password=","spring.jpa.hibernate.ddl-auto=create-drop","spring.jpa.properties.hibernate.generate_statistics=true"})
class InventoryOperationTests {
    @Autowired InventoryOperationService operations;
    @Autowired InventoryRepository inventory;
    @Autowired JdbcTemplate jdbc;
    @Autowired jakarta.persistence.EntityManagerFactory factory;
    @Autowired com.givi.ecommerce.inventoryservice.service.InventoryService stockService;
    @BeforeEach void seed() {
        jdbc.execute("CREATE TABLE IF NOT EXISTS inventory_operations(operation_id VARCHAR(36) PRIMARY KEY,product_id BIGINT NOT NULL,quantity INT NOT NULL,state VARCHAR(20) NOT NULL,updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        jdbc.update("DELETE FROM inventory_operations");inventory.deleteAll();
        var stock=new Inventory();stock.setProductId(1001L);stock.setQuantity(100);inventory.save(stock);
    }
    int quantity() { return inventory.findByProductId(1001L).orElseThrow().getQuantity(); }
    @Test void overflowingIncreaseIsRejectedAndDoesNotPersistNegativeStock() {
        var stock=inventory.findByProductId(1001L).orElseThrow();stock.setQuantity(Integer.MAX_VALUE);inventory.saveAndFlush(stock);
        var request=new com.givi.ecommerce.inventoryservice.dto.request.UpdateStockRequest();request.setQuantity(1);
        assertThatThrownBy(()->stockService.increaseStock(1001L,request)).isInstanceOfSatisfying(ResponseStatusException.class,e->assertThat(e.getStatusCode().value()).isEqualTo(400));
        assertThat(quantity()).isEqualTo(Integer.MAX_VALUE);
    }
    @Test void initializingInventoryTwiceDoesNotResetExistingStock() throws Exception {
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        server.createContext("/",exchange->{calls.incrementAndGet();exchange.sendResponseHeaders(200,-1);exchange.close();});server.start();
        var factory=new com.givi.ecommerce.inventoryservice.config.HttpClientConfig().serviceRequestFactory(1000,3000,500,4,2);
        try{
            var provisioner=new com.givi.ecommerce.inventoryservice.service.InventoryProvisioner(jdbc,inventory,stockService,org.springframework.web.client.RestClient.builder(),factory,"http://127.0.0.1:"+server.getAddress().getPort());
            assertThat(provisioner.provision(1002L).getQuantity()).isZero();
            stockService.increaseStock(1002L,new com.givi.ecommerce.inventoryservice.dto.request.UpdateStockRequest(3));
            assertThat(provisioner.provision(1002L).getQuantity()).isEqualTo(3);assertThat(calls.get()).isEqualTo(1);
        } finally {server.stop(0);factory.destroy();}
    }
    @Test void repeatedStockReadsUseOneStatementAndReuseTheQueryPlan() {
        quantity();
        var stats=factory.unwrap(org.hibernate.SessionFactory.class).getStatistics();stats.clear();
        for(int i=0;i<20;i++)assertThat(quantity()).isEqualTo(100);
        assertThat(stats.getPrepareStatementCount()).isEqualTo(20);
        assertThat(stats.getQueryPlanCacheHitCount()).isGreaterThan(0);
    }
    @Test void concurrentDuplicateReservationsAndCancellationsChangeStockExactlyOnce() throws Exception {
        String id=UUID.randomUUID().toString();
        try(var pool=Executors.newFixedThreadPool(8)) {
            var tasks=IntStream.range(0,8).mapToObj(i->pool.submit(()->operations.reserve(id,1001,5))).toList();
            for(var task:tasks)task.get();
            assertThat(quantity()).isEqualTo(95);
            var cancellations=IntStream.range(0,8).mapToObj(i->pool.submit(()->operations.cancel(id,1001,5))).toList();
            for(var task:cancellations)task.get();
            assertThat(quantity()).isEqualTo(100);
        }
    }
    @Test void cancellationBeforeDelayedReservePreventsLateStockLoss() {
        String id=UUID.randomUUID().toString();operations.cancel(id,1001,5);
        assertThatThrownBy(()->operations.reserve(id,1001,5)).isInstanceOfSatisfying(ResponseStatusException.class,e->assertThat(e.getStatusCode().value()).isEqualTo(409));
        assertThat(quantity()).isEqualTo(100);
    }
    @Test void operationKeyCannotBeReusedForDifferentQuantity() {
        String id=UUID.randomUUID().toString();operations.reserve(id,1001,5);
        assertThatThrownBy(()->operations.reserve(id,1001,6)).isInstanceOf(ResponseStatusException.class);
        assertThat(quantity()).isEqualTo(95);
    }
    @Test void rejectedReservationDoesNotCreateAStockReductionToUndo() {
        String id=UUID.randomUUID().toString();
        assertThatThrownBy(()->operations.reserve(id,1001,101)).isInstanceOf(RuntimeException.class);
        operations.cancel(id,1001,101);
        assertThat(quantity()).isEqualTo(100);
    }
}
