package com.givi.ecommerce.productservice.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(name="product_inventory_outbox")
public class InventoryProvisioning {
    @Id @Column(name="product_id") private Long productId;
    @Column(nullable=false) private String state;
    @Column(name="next_attempt",nullable=false) private LocalDateTime nextAttempt;
    protected InventoryProvisioning() {}
    public InventoryProvisioning(Long productId){this.productId=productId;state="PENDING";nextAttempt=LocalDateTime.now();}
    public Long getProductId(){return productId;}
}
