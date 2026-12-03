package com.givi.ecommerce.productservice.service;

import com.givi.ecommerce.productservice.client.InventoryClient;
import com.givi.ecommerce.productservice.repository.InventoryProvisioningRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.*;
import java.time.LocalDateTime;

@Component
@ConditionalOnProperty(name="catalog.provisioning.enabled",havingValue="true",matchIfMissing=true)
public class InventoryProvisioningWorker {
    public record Requested(Long productId) {}
    private final InventoryProvisioningRepository outbox;
    private final InventoryClient inventory;
    private final java.util.concurrent.Executor executor;
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(InventoryProvisioningWorker.class);
    public InventoryProvisioningWorker(InventoryProvisioningRepository outbox,InventoryClient inventory,
            @org.springframework.beans.factory.annotation.Qualifier("inventoryProvisioningExecutor") java.util.concurrent.Executor executor){this.outbox=outbox;this.inventory=inventory;this.executor=executor;}
    @org.springframework.context.annotation.Bean(name="inventoryProvisioningExecutor")
    static org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor executor(){
        var executor=new org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);executor.setMaxPoolSize(2);executor.setQueueCapacity(64);
        executor.setThreadNamePrefix("stock-provision-");executor.setWaitForTasksToCompleteOnShutdown(true);executor.setAwaitTerminationSeconds(5);
        return executor;
    }
    @TransactionalEventListener(phase=TransactionPhase.AFTER_COMMIT)
    public void committed(Requested event){
        // Release the request's committed SQL connection before doing REST or
        // acquiring another transaction. A full queue remains in the outbox.
        try{executor.execute(()->provision(event.productId()));}
        catch(java.util.concurrent.RejectedExecutionException ignored){}
    }
    @Scheduled(fixedDelayString="${catalog.provisioning.retry-ms:5000}")
    public void retry(){
        try {for(var item:outbox.findTop20ByStateAndNextAttemptLessThanEqualOrderByProductId("PENDING",LocalDateTime.now()))provision(item.getProductId());}
        catch(RuntimeException e){log.warn("Inventory provisioning journal unavailable: {}",e.getClass().getSimpleName());}
    }
    private void provision(Long id){
        try {inventory.initialize(id);outbox.complete(id);}
        catch(RuntimeException e){
            try {outbox.defer(id,LocalDateTime.now().plusSeconds(15));}catch(RuntimeException ignored){}
            log.warn("Inventory provisioning deferred for product {}: {}",id,e.getClass().getSimpleName());
        }
    }
}
