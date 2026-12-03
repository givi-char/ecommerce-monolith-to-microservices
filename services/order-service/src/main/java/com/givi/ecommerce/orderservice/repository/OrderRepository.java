package com.givi.ecommerce.orderservice.repository;

import com.givi.ecommerce.orderservice.entity.Order;
import com.givi.ecommerce.orderservice.enums.OrderStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface OrderRepository
        extends JpaRepository<Order, Long> {

    @Query("select distinct o from Order o left join fetch o.items where o.userId = :userId")
    List<Order> findByUserId(
            @Param("userId") Long userId
    );

    @Query(value = "select o from Order o where o.userId = :userId",
            countQuery = "select count(o) from Order o where o.userId = :userId")
    Page<Order> findByUserId(
            @Param("userId") Long userId,
            Pageable pageable
    );

    @Override
    @EntityGraph(attributePaths = {"items"})
    Optional<Order> findById(
            Long id
    );

    long countByStatus(
            OrderStatus status
    );
}
