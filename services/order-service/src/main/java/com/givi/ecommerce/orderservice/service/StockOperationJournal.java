package com.givi.ecommerce.orderservice.service;

import com.givi.ecommerce.orderservice.client.InventoryClient;
import com.givi.ecommerce.orderservice.dto.CreateOrderItemRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.UUID;

@Service
public class StockOperationJournal {
    public record Operation(String id, long productId, int quantity) {}
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(StockOperationJournal.class);
    private final JdbcTemplate jdbc;
    private final InventoryClient inventory;
    public StockOperationJournal(JdbcTemplate jdbc, InventoryClient inventory) { this.jdbc=jdbc;this.inventory=inventory; }

    @Transactional
    public List<Operation> prepare(String saga, List<CreateOrderItemRequest> items) {
        return items.stream().map(item->{
            var op=new Operation(UUID.randomUUID().toString(),item.getProductId(),item.getQuantity());
            jdbc.update("INSERT INTO order_stock_operations(operation_id,saga_id,product_id,quantity,state) VALUES (?,?,?,?,'PENDING')",op.id(),saga,op.productId(),op.quantity());
            return op;
        }).toList();
    }

    // Called inside the same local transaction that inserts the order.
    public void complete(String saga, long orderId, int expected) {
        int changed=jdbc.update("UPDATE order_stock_operations SET state='COMPLETED',order_id=?,updated_at=CURRENT_TIMESTAMP WHERE saga_id=? AND state='PENDING'",orderId,saga);
        if(changed!=expected) throw new IllegalStateException("Stock operation was already abandoned");
        int checkout=jdbc.update("UPDATE checkout_requests SET state='COMPLETED',order_id=?,updated_at=CURRENT_TIMESTAMP WHERE saga_id=? AND state='PROCESSING'",orderId,saga);
        if(checkout==0&&jdbc.queryForObject("SELECT COUNT(*) FROM checkout_requests WHERE saga_id=?",Long.class,saga)>0)
            throw new IllegalStateException("Checkout claim was already abandoned");
    }

    public void abandon(String saga) {
        jdbc.update("UPDATE order_stock_operations SET state='CANCEL_PENDING',updated_at=CURRENT_TIMESTAMP WHERE saga_id=? AND state='PENDING'",saga);
        jdbc.update("UPDATE checkout_requests SET state='FAILED',updated_at=CURRENT_TIMESTAMP WHERE saga_id=? AND state='PROCESSING'",saga);
    }

    public void compensate(String saga) {
        var operations=jdbc.query("SELECT operation_id,product_id,quantity FROM order_stock_operations WHERE saga_id=? AND state='CANCEL_PENDING'",(r,n)->new Operation(r.getString(1),r.getLong(2),r.getInt(3)),saga);
        for(var op:operations) {
            inventory.cancelReservation(op.productId(),op.quantity(),op.id());
            jdbc.update("UPDATE order_stock_operations SET state='CANCELLED',updated_at=CURRENT_TIMESTAMP WHERE operation_id=? AND state='CANCEL_PENDING'",op.id());
        }
    }

    @Scheduled(fixedDelayString="${orders.stock.recovery-delay-ms:5000}",initialDelayString="${orders.stock.recovery-initial-delay-ms:5000}")
    public void recover() {
        try {
            // A crashed process cannot strand reserved stock indefinitely.
            // 15 minutes exceeds the bounded 50-item synchronous request path.
            jdbc.update("UPDATE order_stock_operations SET state='CANCEL_PENDING',updated_at=CURRENT_TIMESTAMP WHERE state='PENDING' AND updated_at < DATE_SUB(CURRENT_TIMESTAMP, INTERVAL 15 MINUTE)");
            jdbc.update("UPDATE checkout_requests SET state='FAILED',updated_at=CURRENT_TIMESTAMP WHERE state='PROCESSING' AND saga_id IN (SELECT saga_id FROM order_stock_operations WHERE state='CANCEL_PENDING')");
            var sagas=jdbc.queryForList("SELECT DISTINCT saga_id FROM order_stock_operations WHERE state='CANCEL_PENDING' LIMIT 100",String.class);
            for(String saga:sagas) {
                try { compensate(saga); } catch(RuntimeException e) { log.warn("Stock reconciliation deferred for saga {}: {}",saga,e.getClass().getSimpleName()); }
            }
        } catch(RuntimeException e) { log.warn("Stock recovery journal unavailable: {}",e.getClass().getSimpleName()); }
    }
}
