package com.givi.ecommerce.inventoryservice.service;

import com.givi.ecommerce.inventoryservice.dto.response.InventoryResponse;
import com.givi.ecommerce.inventoryservice.entity.Inventory;
import com.givi.ecommerce.inventoryservice.exception.InsufficientStockException;
import com.givi.ecommerce.inventoryservice.exception.InventoryNotFoundException;
import com.givi.ecommerce.inventoryservice.mapper.InventoryMapper;
import com.givi.ecommerce.inventoryservice.repository.InventoryRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.util.UUID;

@Service
public class InventoryOperationService {
    private final JdbcTemplate jdbc;
    private final InventoryRepository inventory;
    private final InventoryMapper mapper;

    public InventoryOperationService(JdbcTemplate jdbc, InventoryRepository inventory, InventoryMapper mapper) {
        this.jdbc=jdbc; this.inventory=inventory; this.mapper=mapper;
    }

    @Transactional
    public InventoryResponse reserve(String operation, long product, int quantity) {
        String state=lock(operation,product,quantity);
        if (state.equals("CANCELLED")) throw new ResponseStatusException(HttpStatus.CONFLICT,"Reservation already cancelled");
        Inventory stock=stockForUpdate(product);
        if (!state.equals("RESERVED")) {
            if (stock.getQuantity()<quantity) throw new InsufficientStockException("Insufficient stock for product id: "+product);
            stock.setQuantity(stock.getQuantity()-quantity);
            jdbc.update("UPDATE inventory_operations SET state='RESERVED', updated_at=CURRENT_TIMESTAMP WHERE operation_id=?",operation);
        }
        return mapper.toResponse(stock);
    }

    @Transactional
    public InventoryResponse cancel(String operation, long product, int quantity) {
        String state=lock(operation,product,quantity);
        Inventory stock=stockForUpdate(product);
        if (state.equals("RESERVED")) stock.setQuantity(Math.addExact(stock.getQuantity(),quantity));
        // A cancellation arriving before reserve is a durable tombstone. A late
        // reserve cannot subsequently remove stock for an abandoned order.
        jdbc.update("UPDATE inventory_operations SET state='CANCELLED', updated_at=CURRENT_TIMESTAMP WHERE operation_id=?",operation);
        return mapper.toResponse(stock);
    }

    private String lock(String operation, long product, int quantity) {
        try { if(!UUID.fromString(operation).toString().equals(operation))throw new IllegalArgumentException(); } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid operation id");
        }
        if (quantity<1) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Quantity must be positive");
        jdbc.update("INSERT INTO inventory_operations(operation_id,product_id,quantity,state) VALUES (?,?,?,'PENDING') ON DUPLICATE KEY UPDATE operation_id=operation_id",operation,product,quantity);
        return jdbc.queryForObject("SELECT product_id,quantity,state FROM inventory_operations WHERE operation_id=? FOR UPDATE",(r,n)->{
            if(r.getLong(1)!=product||r.getInt(2)!=quantity) throw new ResponseStatusException(HttpStatus.CONFLICT,"Operation id reused with different input");
            return r.getString(3);
        },operation);
    }
    private Inventory stockForUpdate(long product) {
        return inventory.findByProductIdForUpdate(product).orElseThrow(()->new InventoryNotFoundException("Inventory not found for product id: "+product));
    }
}
