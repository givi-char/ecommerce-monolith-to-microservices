package com.givi.ecommerce.productservice.repository;

import com.givi.ecommerce.productservice.entity.InventoryProvisioning;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.*;
import java.time.LocalDateTime;
import java.util.List;

public interface InventoryProvisioningRepository extends JpaRepository<InventoryProvisioning,Long> {
    List<InventoryProvisioning> findTop20ByStateAndNextAttemptLessThanEqualOrderByProductId(String state,LocalDateTime now);
    @Modifying @Transactional(propagation=Propagation.REQUIRES_NEW)
    @Query("update InventoryProvisioning p set p.state='COMPLETED' where p.productId=:id")
    void complete(@Param("id") Long id);
    @Modifying @Transactional(propagation=Propagation.REQUIRES_NEW)
    @Query("update InventoryProvisioning p set p.nextAttempt=:next where p.productId=:id and p.state='PENDING'")
    void defer(@Param("id") Long id,@Param("next") LocalDateTime next);
}
