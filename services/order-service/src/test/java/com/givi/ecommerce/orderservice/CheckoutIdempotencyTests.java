package com.givi.ecommerce.orderservice;

import com.givi.ecommerce.orderservice.client.*;
import com.givi.ecommerce.orderservice.dto.*;
import com.givi.ecommerce.orderservice.repository.OrderRepository;
import com.givi.ecommerce.orderservice.service.CheckoutCoordinator;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.server.ResponseStatusException;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:checkout;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver","spring.datasource.username=sa","spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop","security.jwt.access-secret=unit-test-access-key-at-least-thirty-two-bytes",
        "orders.stock.recovery-initial-delay-ms=3600000"})
class CheckoutIdempotencyTests {
    @Autowired CheckoutCoordinator checkout;
    @Autowired OrderRepository orders;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean InventoryClient inventory;
    @MockitoBean ProductClient products;
    @BeforeEach void prepare(){
        jdbc.execute("CREATE TABLE IF NOT EXISTS checkout_requests(user_id BIGINT,key_hash VARCHAR(64),request_hash VARCHAR(64),saga_id VARCHAR(36) UNIQUE,state VARCHAR(20),order_id BIGINT,updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,PRIMARY KEY(user_id,key_hash))");
        jdbc.execute("CREATE TABLE IF NOT EXISTS order_stock_operations(operation_id VARCHAR(36) PRIMARY KEY,saga_id VARCHAR(36),product_id BIGINT,quantity INT,state VARCHAR(20),order_id BIGINT,updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        jdbc.update("DELETE FROM checkout_requests");jdbc.update("DELETE FROM order_stock_operations");orders.deleteAll();
        var product=new ProductResponse();product.setId(1L);product.setStatus("ACTIVE");
        var money=new ProductResponse.MoneyResponse();money.setAmount(BigDecimal.ONE);money.setCurrency("USD");product.setPrice(money);
        when(products.getProductById(1L)).thenReturn(product);
    }
    private CreateOrderRequest request(int quantity){
        var item=new CreateOrderItemRequest();item.setProductId(1L);item.setQuantity(quantity);item.setPriceAmount(BigDecimal.ONE);item.setCurrency("USD");
        var request=new CreateOrderRequest();request.setItems(List.of(item));return request;
    }
    @Test void replayReturnsCommittedOrderWithoutReservingStockAgain(){
        var first=checkout.createOrReplay(77L,"stable-client-key",request(2));
        var replay=checkout.createOrReplay(77L,"stable-client-key",request(2));
        assertThat(replay.getId()).isEqualTo(first.getId());assertThat(orders.count()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT order_id FROM checkout_requests WHERE user_id=77",Long.class)).isEqualTo(first.getId());
        assertThat(jdbc.queryForObject("SELECT state FROM order_stock_operations",String.class)).isEqualTo("COMPLETED");
        verify(inventory,times(1)).reserveStock(eq(1L),eq(2),anyString());
    }
    @Test void changedPayloadWithSameKeyIsRejected(){
        checkout.createOrReplay(77L,"stable-client-key",request(2));
        assertThatThrownBy(()->checkout.createOrReplay(77L,"stable-client-key",request(3)))
                .isInstanceOfSatisfying(com.givi.ecommerce.orderservice.exception.CheckoutConflictException.class,e->assertThat(e.getState()).isEqualTo("KEY_REUSED"));
        assertThat(orders.count()).isEqualTo(1);verify(inventory,times(1)).reserveStock(anyLong(),anyInt(),anyString());
    }
    @Test void simultaneousRetriesAcrossThreadsCreateOnlyOneOrder() throws Exception {
        when(inventory.reserveStock(anyLong(),anyInt(),anyString())).thenAnswer(call->{Thread.sleep(100);return null;});
        try(var pool=Executors.newFixedThreadPool(8)){
            var start=new CountDownLatch(1);
            var tasks=new ArrayList<Future<Long>>();
            for(int i=0;i<8;i++)tasks.add(pool.submit(()->{start.await();try{return checkout.createOrReplay(77L,"concurrent-client-key",request(2)).getId();}
                catch(com.givi.ecommerce.orderservice.exception.CheckoutConflictException e){assertThat(e.getState()).isEqualTo("PROCESSING");return null;}}));
            start.countDown();var ids=new HashSet<Long>();for(var task:tasks){Long id=task.get(20,TimeUnit.SECONDS);if(id!=null)ids.add(id);}
            assertThat(ids).hasSize(1);assertThat(checkout.createOrReplay(77L,"concurrent-client-key",request(2)).getId()).isIn(ids);
        }
        assertThat(orders.count()).isEqualTo(1);verify(inventory,times(1)).reserveStock(anyLong(),anyInt(),anyString());
    }
    @Test void failedCheckoutCannotBeReplayedAsANewReservation(){
        when(products.getProductById(1L)).thenThrow(new IllegalStateException("upstream unavailable"));
        assertThatThrownBy(()->checkout.createOrReplay(77L,"failed-client-key",request(2))).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("SELECT state FROM checkout_requests",String.class)).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT state FROM order_stock_operations",String.class)).isEqualTo("CANCELLED");
        assertThatThrownBy(()->checkout.createOrReplay(77L,"failed-client-key",request(2))).isInstanceOf(com.givi.ecommerce.orderservice.exception.CheckoutConflictException.class);
        assertThat(orders.count()).isZero();verify(inventory,never()).reserveStock(anyLong(),anyInt(),anyString());
    }
}
