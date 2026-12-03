package com.givi.ecommerce.orderservice.service;

import com.givi.ecommerce.orderservice.dto.*;
import com.givi.ecommerce.orderservice.service.impl.OrderServiceImpl;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

@Service
public class CheckoutCoordinator {
    private final JdbcTemplate jdbc;
    private final StockOperationJournal journal;
    private final OrderServiceImpl orders;
    private final TransactionTemplate transaction;
    public CheckoutCoordinator(JdbcTemplate jdbc,StockOperationJournal journal,OrderServiceImpl orders,PlatformTransactionManager manager){
        this.jdbc=jdbc;this.journal=journal;this.orders=orders;transaction=new TransactionTemplate(manager);
        transaction.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }
    private record Claim(String saga,Long orderId,List<StockOperationJournal.Operation> operations) {}
    public OrderResponse createOrReplay(Long userId,String key,CreateOrderRequest request){
        if(key==null||key.length()<8||key.length()>128)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Idempotency-Key must contain 8..128 characters");
        String fingerprint=hash(request.getItems().stream().map(i->hash(i.getProductId()+":"+i.getQuantity()+":"+i.getPriceAmount().stripTrailingZeros().toPlainString()+":"+i.getCurrency().toUpperCase(Locale.ROOT))).reduce("",(a,b)->a+b));
        String keyHash=hash(key);
        Claim claim=transaction.execute(status->{
            String saga=UUID.randomUUID().toString();
            // InnoDB INSERT IGNORE acquires shared locks on duplicate keys.
            // Concurrent retries then deadlock when upgrading via FOR UPDATE.
            // A no-op upsert takes the exclusive row lock immediately instead.
            jdbc.update("INSERT INTO checkout_requests(user_id,key_hash,request_hash,saga_id,state) VALUES (?,?,?,?,'PROCESSING') ON DUPLICATE KEY UPDATE key_hash=checkout_requests.key_hash",userId,keyHash,fingerprint,saga);
            var row=jdbc.queryForMap("SELECT request_hash,saga_id,state,order_id FROM checkout_requests WHERE user_id=? AND key_hash=? FOR UPDATE",userId,keyHash);
            if(!fingerprint.equals(row.get("request_hash")))throw new com.givi.ecommerce.orderservice.exception.CheckoutConflictException("KEY_REUSED","Idempotency-Key reused with different input");
            // JDBC affected-row counts vary with CLIENT_FOUND_ROWS. The unique
            // generated saga identifies insertion without relying on that option.
            if(saga.equals(row.get("saga_id")))return new Claim(saga,null,journal.prepare(saga,request.getItems()));
            if("COMPLETED".equals(row.get("state")))return new Claim(row.get("saga_id").toString(),((Number)row.get("order_id")).longValue(),List.of());
            boolean processing="PROCESSING".equals(row.get("state"));
            throw new com.givi.ecommerce.orderservice.exception.CheckoutConflictException(processing?"PROCESSING":"FAILED",
                    processing?"Checkout is processing; retry with the same key":"This checkout attempt failed; review the error before starting a new attempt");
        });
        if(claim.orderId()!=null)return orders.getOrderById(claim.orderId());
        return orders.createPreparedOrder(userId,request,claim.saga(),claim.operations());
    }
    private static String hash(String value){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
}
