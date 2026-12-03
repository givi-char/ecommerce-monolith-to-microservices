package com.givi.ecommerce.orderservice;

import com.givi.ecommerce.orderservice.config.ReadinessWarmup;
import com.givi.ecommerce.orderservice.dto.OrderResponse;
import com.givi.ecommerce.orderservice.repository.OrderRepository;
import com.givi.ecommerce.orderservice.service.OrderService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ReadinessWarmupTests {
    @Test
    void initializesTheNonEmptyUserQueryAndItsResponseBeforeReadiness() {
        var orders=mock(OrderService.class);
        var repository=mock(OrderRepository.class);
        var json=mock(ObjectMapper.class);
        var order=mock(OrderResponse.class);
        when(order.getUserId()).thenReturn(42L);
        when(orders.getAllOrders(any(Pageable.class))).thenReturn(new PageImpl<>(List.of(order)));
        when(orders.getOrdersByUser(eq(-1L),any(Pageable.class))).thenReturn(Page.empty());
        var userPage=new PageImpl<>(List.of(order));
        when(orders.getOrdersByUser(eq(42L),any(Pageable.class))).thenReturn(userPage);

        new ReadinessWarmup(orders,repository,json).run(new DefaultApplicationArguments());

        verify(orders).getOrdersByUser(eq(42L),argThat(p->p.getPageNumber()==0&&p.getPageSize()==20));
        verify(json).writeValueAsBytes(same(userPage));
        verify(repository,never()).save(any());
    }

    @Test
    void anEmptyDatabaseStillStartsWithoutCreatingAnOrderOrAccount() {
        var orders=mock(OrderService.class);
        var repository=mock(OrderRepository.class);
        var json=mock(ObjectMapper.class);
        when(orders.getAllOrders(any(Pageable.class))).thenReturn(Page.empty());
        when(orders.getOrdersByUser(eq(-1L),any(Pageable.class))).thenReturn(Page.empty());

        assertDoesNotThrow(()->new ReadinessWarmup(orders,repository,json).run(new DefaultApplicationArguments()));

        verify(orders,never()).getOrdersByUser(longThat(id->id>0),any(Pageable.class));
        verify(repository,never()).save(any());
    }
}
