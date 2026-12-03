package com.givi.ecommerce.orderservice.config;

import com.givi.ecommerce.orderservice.repository.OrderRepository;
import com.givi.ecommerce.orderservice.service.OrderService;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.data.domain.PageRequest;
import tools.jackson.databind.ObjectMapper;
import com.givi.ecommerce.orderservice.dto.OrderResponse;
import com.givi.ecommerce.orderservice.dto.OrderItemResponse;
import com.givi.ecommerce.orderservice.common.Money;
import com.givi.ecommerce.orderservice.enums.OrderStatus;
import org.springframework.data.domain.PageImpl;
import java.util.List;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@Component
@Profile("performance")
public class ReadinessWarmup implements ApplicationRunner {
    private final OrderService orders;
    private final OrderRepository repository;
    private final ObjectMapper json;
    public ReadinessWarmup(OrderService orders, OrderRepository repository, ObjectMapper json) { this.orders=orders;this.repository=repository;this.json=json; }
    public void run(ApplicationArguments args) {
        repository.findById(-1L);
        json.writeValueAsBytes(orders.getOrdersByUser(-1L,PageRequest.of(0,20)));
        // A single bounded read also initializes item mapping when data exists.
        var existing=orders.getAllOrders(PageRequest.of(0,1));
        json.writeValueAsBytes(existing);
        // An empty user page does not execute Hibernate's non-empty result/item
        // hydration path. Prime that actual query with one locally owned order.
        // No remote user lookup, token issuance or database write is needed.
        if(existing.hasContent()) {
            Long userId=existing.getContent().getFirst().getUserId();
            if(userId!=null&&userId>0)
                json.writeValueAsBytes(orders.getOrdersByUser(userId,PageRequest.of(0,20)));
        }
        // An empty database still needs the non-empty response codecs warmed.
        // This is only an in-memory DTO: no order or inventory write occurs.
        var price=new Money(BigDecimal.ONE,"USD");
        var now=LocalDateTime.now();
        var sample=new OrderResponse(-1L,-1L,price,OrderStatus.CREATED,
                List.of(new OrderItemResponse(-1L,-1L,1,price)),now,now);
        json.writeValueAsBytes(new PageImpl<>(List.of(sample),PageRequest.of(0,20),1));
        json.readValue("{\"id\":-1,\"email\":\"__readiness__@example.invalid\",\"roles\":[\"ROLE_USER\"]}",
                com.givi.ecommerce.orderservice.security.AccountVerifier.Account.class);
    }
}
