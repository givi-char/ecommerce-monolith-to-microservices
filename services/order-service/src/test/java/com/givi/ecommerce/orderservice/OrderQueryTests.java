package com.givi.ecommerce.orderservice;

import com.givi.ecommerce.orderservice.entity.Order;
import com.givi.ecommerce.orderservice.repository.OrderRepository;
import com.givi.ecommerce.orderservice.service.StockOperationJournal;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:order-queries;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver","spring.datasource.username=sa","spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop","spring.jpa.properties.hibernate.generate_statistics=true",
        "security.jwt.access-secret=unit-test-access-key-at-least-thirty-two-bytes"})
class OrderQueryTests {
    @Autowired OrderRepository orders;
    @Autowired jakarta.persistence.EntityManagerFactory factory;
    @MockitoBean StockOperationJournal journal;
    @Autowired com.givi.ecommerce.orderservice.service.OrderService service;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

    private Order order(Long owner) {
        var order=new Order();order.setUserId(owner);
        order.setStatus(com.givi.ecommerce.orderservice.enums.OrderStatus.values()[0]);
        order.setTotalAmount(new com.givi.ecommerce.orderservice.common.Money(new java.math.BigDecimal("21.98"),"USD"));
        for(int i=0;i<2;i++){
            var item=new com.givi.ecommerce.orderservice.entity.OrderItem();item.setOrder(order);
            item.setProductId(10L+i);item.setQuantity(1);
            item.setPrice(new com.givi.ecommerce.orderservice.common.Money(new java.math.BigDecimal("10.99"),"USD"));
            order.getItems().add(item);
        }
        return orders.saveAndFlush(order);
    }
    @Test void historyReadModelPreservesFieldsItemsTotalsAndOwnerBoundaryWithoutEntityHydration() {
        var ids=new java.util.ArrayList<Long>();for(int i=0;i<25;i++)ids.add(order(101L).getId());
        order(102L);
        var expected=service.getOrderById(ids.getLast());
        var stats=factory.unwrap(SessionFactory.class).getStatistics();stats.clear();
        var page=service.getOrdersByUser(101L,PageRequest.of(0,10,org.springframework.data.domain.Sort.by("id").descending()));
        assertThat(stats.getPrepareStatementCount()).isZero();
        assertThat(page.getTotalElements()).isEqualTo(25);
        assertThat(page.getContent()).hasSize(10).allMatch(o->o.getUserId().equals(101L));
        assertThat(page.getContent().getFirst()).usingRecursiveComparison().isEqualTo(expected);
        assertThat(page.getContent()).allSatisfy(o->assertThat(o.getItems()).hasSize(2));
    }
    @Test void historyReadModelKeepsLastAndEmptyPageTotalsAndReadsCurrentValues() {
        var first=order(201L);order(201L);order(201L);
        assertThat(service.getOrdersByUser(201L,PageRequest.of(0,2)).getTotalElements()).isEqualTo(3);
        var last=service.getOrdersByUser(201L,PageRequest.of(1,2));
        assertThat(last.getTotalElements()).isEqualTo(3);assertThat(last.getContent()).hasSize(1);
        var empty=service.getOrdersByUser(201L,PageRequest.of(2,2));
        assertThat(empty.getTotalElements()).isEqualTo(3);assertThat(empty.getContent()).isEmpty();
        assertThat(service.getOrdersByUser(999999L,PageRequest.of(0,2)).getTotalElements()).isZero();
        jdbc.update("UPDATE order_items SET quantity=9 WHERE order_id=?",first.getId());
        assertThat(service.getOrdersByUser(201L,PageRequest.of(0,2)).getContent().getFirst().getItems())
                .allSatisfy(item->assertThat(item.getQuantity()).isEqualTo(9));
    }
    @Test void otherServiceSortsRetainTheRepositoryPath() {
        order(301L);order(301L);
        var pageable=PageRequest.of(0,1,org.springframework.data.domain.Sort.by("createdAt").descending());
        var expected=orders.findByUserId(301L,pageable).getContent().getFirst().getId();
        var stats=factory.unwrap(SessionFactory.class).getStatistics();stats.clear();
        assertThat(service.getOrdersByUser(301L,pageable).getContent().getFirst().getId()).isEqualTo(expected);
        assertThat(stats.getPrepareStatementCount()).isGreaterThan(0);
    }

    @Test void userHistoryPaginationReusesItsQueryPlansAndKeepsItsTotal() {
        for(int i=0;i<3;i++) {
            var order=new Order();order.setUserId(42L);
            order.setTotalAmount(new com.givi.ecommerce.orderservice.common.Money(java.math.BigDecimal.ONE,"USD"));
            order.setStatus(com.givi.ecommerce.orderservice.enums.OrderStatus.values()[0]);
            orders.saveAndFlush(order);
        }
        var pageable=PageRequest.of(0,2);
        orders.findByUserId(42L,pageable);
        var stats=factory.unwrap(SessionFactory.class).getStatistics();stats.clear();
        for(int i=0;i<10;i++) {
            var page=orders.findByUserId(42L,pageable);
            assertThat(page.getTotalElements()).isEqualTo(3);
            assertThat(page.getContent()).hasSize(2).allMatch(o->o.getUserId().equals(42L));
        }
        assertThat(stats.getPrepareStatementCount()).isEqualTo(20);
        assertThat(stats.getQueryPlanCacheHitCount()).isGreaterThan(0);
    }
}
