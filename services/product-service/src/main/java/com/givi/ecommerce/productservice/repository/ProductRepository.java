package com.givi.ecommerce.productservice.repository;

import com.givi.ecommerce.productservice.entity.Product;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.util.Optional;

public interface ProductRepository extends JpaRepository<Product, Long> {

    @Override
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    @Query(value = "select p from Product p left join fetch p.category left join fetch p.brand",
            countQuery = "select count(p) from Product p")
    Page<Product> findAll(Pageable pageable);

    @Override
    @Query("select p from Product p left join fetch p.category left join fetch p.brand where p.id = :id")
    Optional<Product> findById(@Param("id") Long id);

    Optional<Product> findBySku(String sku);

    boolean existsBySku(String sku);
    @Query(value="select p from Product p left join fetch p.category left join fetch p.brand where lower(p.name) like lower(concat('%',:query,'%'))",
            countQuery="select count(p) from Product p where lower(p.name) like lower(concat('%',:query,'%'))")
    Page<Product> search(@Param("query") String query,Pageable pageable);
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Product p where p.id=:id")
    Optional<Product> findForUpdate(@Param("id") Long id);
}
