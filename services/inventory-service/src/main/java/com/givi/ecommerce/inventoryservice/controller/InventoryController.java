package com.givi.ecommerce.inventoryservice.controller;

import com.givi.ecommerce.inventoryservice.dto.request.UpdateStockRequest;
import com.givi.ecommerce.inventoryservice.dto.response.InventoryResponse;
import com.givi.ecommerce.inventoryservice.service.InventoryService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/inventory")
public class InventoryController {

    private final InventoryService inventoryService;
    private final com.givi.ecommerce.inventoryservice.service.InventoryOperationService operations;
    private final com.givi.ecommerce.inventoryservice.service.InventoryProvisioner provisioner;

    public InventoryController(InventoryService inventoryService, com.givi.ecommerce.inventoryservice.service.InventoryOperationService operations,
            com.givi.ecommerce.inventoryservice.service.InventoryProvisioner provisioner) {
        this.inventoryService = inventoryService;
        this.operations = operations;
        this.provisioner = provisioner;
    }

    @PostMapping("/{productId}")
    public ResponseEntity<InventoryResponse> provision(@PathVariable @jakarta.validation.constraints.Positive Long productId) {
        return ResponseEntity.ok(provisioner.provision(productId));
    }

    @GetMapping({"/{productId}","/products/{productId}/stock"})
    public ResponseEntity<InventoryResponse> getInventoryByProductId(
            @PathVariable Long productId
    ) {

        return ResponseEntity.ok(
                inventoryService.getInventoryByProductId(productId)
        );
    }

    @PutMapping("/{productId}/increase")
    public ResponseEntity<InventoryResponse> increaseStock(
            @PathVariable Long productId,
            @Valid @RequestBody UpdateStockRequest request
    ) {

        return ResponseEntity.ok(
                inventoryService.increaseStock(productId, request)
        );
    }

    @PutMapping("/{productId}/reduce")
    public ResponseEntity<InventoryResponse> reduceStock(
            @PathVariable Long productId,
            @RequestHeader(value = "Idempotency-Key", required = false) String operationId,
            @Valid @RequestBody UpdateStockRequest request
    ) {

        return ResponseEntity.ok(
                operationId == null ? inventoryService.reduceStock(productId, request)
                        : operations.reserve(operationId, productId, request.getQuantity())
        );
    }

    @PutMapping("/{productId}/reservations/{operationId}/cancel")
    public ResponseEntity<InventoryResponse> cancelReservation(
            @PathVariable Long productId, @PathVariable String operationId,
            @Valid @RequestBody UpdateStockRequest request) {
        return ResponseEntity.ok(operations.cancel(operationId, productId, request.getQuantity()));
    }
}
