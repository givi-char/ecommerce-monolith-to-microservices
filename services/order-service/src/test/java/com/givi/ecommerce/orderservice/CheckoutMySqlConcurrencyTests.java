package com.givi.ecommerce.orderservice;

import com.givi.ecommerce.orderservice.dto.*;
import com.givi.ecommerce.orderservice.service.*;
import com.givi.ecommerce.orderservice.service.impl.OrderServiceImpl;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named="CHECKOUT_MYSQL_URL",matches=".+")
class CheckoutMySqlConcurrencyTests {
    @ParameterizedTest @ValueSource(booleans={false,true})
    void completedReplayDoesNotDeadlockOrDependOnAffectedRowMode(boolean affectedRows) throws Exception {
        String base=System.getenv("CHECKOUT_MYSQL_URL");
        assertThat(base).isEqualTo("jdbc:mysql://127.0.0.1:13306/");
        String password=System.getenv("CHECKOUT_MYSQL_PASSWORD");
        String schema="ecommerce_checkout_test_"+UUID.randomUUID().toString().replace("-","");
        assertThat(schema).matches("ecommerce_checkout_test_[a-f0-9]{32}");
        String options="?sslMode=DISABLED&allowPublicKeyRetrieval=true";
        var administration=new JdbcTemplate(new DriverManagerDataSource(base+options,"root",password));
        administration.execute("CREATE DATABASE `"+schema+"`");
        try {
            var source=new DriverManagerDataSource(base+schema+options+"&useAffectedRows="+affectedRows,"root",password);
            var jdbc=new JdbcTemplate(source);
            jdbc.execute("CREATE TABLE checkout_requests(user_id BIGINT NOT NULL,key_hash VARCHAR(64) NOT NULL,request_hash VARCHAR(64) NOT NULL,saga_id VARCHAR(36) NOT NULL UNIQUE,state VARCHAR(20) NOT NULL,order_id BIGINT,PRIMARY KEY(user_id,key_hash)) ENGINE=InnoDB");
            var journal=mock(StockOperationJournal.class);
            when(journal.prepare(anyString(),anyList())).thenReturn(List.of());
            var orders=mock(OrderServiceImpl.class);
            var result=new OrderResponse();result.setId(42L);
            when(orders.getOrderById(42L)).thenReturn(result);
            when(orders.createPreparedOrder(anyLong(),any(),anyString(),anyList())).thenAnswer(call->{
                jdbc.update("UPDATE checkout_requests SET state='COMPLETED',order_id=42 WHERE saga_id=?",call.getArgument(2,String.class));return result;
            });
            var checkout=new CheckoutCoordinator(jdbc,journal,orders,new DataSourceTransactionManager(source));
            assertThat(checkout.createOrReplay(77L,"mysql-concurrent-key",request()).getId()).isEqualTo(42L);
            try(var pool=Executors.newFixedThreadPool(16)) {
                for(int round=0;round<4;round++){
                    var start=new CountDownLatch(1);
                    var tasks=new ArrayList<Future<Long>>();
                    for(int i=0;i<16;i++)tasks.add(pool.submit(()->{start.await();return checkout.createOrReplay(77L,"mysql-concurrent-key",request()).getId();}));
                    start.countDown();
                    for(var task:tasks)assertThat(task.get(20,TimeUnit.SECONDS)).isEqualTo(42L);
                }
            }
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM checkout_requests",Long.class)).isEqualTo(1L);
            verify(journal,times(1)).prepare(anyString(),anyList());
            verify(orders,times(1)).createPreparedOrder(anyLong(),any(),anyString(),anyList());
        } finally { administration.execute("DROP DATABASE `"+schema+"`"); }
    }
    private static CreateOrderRequest request(){
        var item=new CreateOrderItemRequest();item.setProductId(1L);item.setQuantity(1);item.setPriceAmount(BigDecimal.ONE);item.setCurrency("USD");
        var request=new CreateOrderRequest();request.setItems(List.of(item));return request;
    }
}
