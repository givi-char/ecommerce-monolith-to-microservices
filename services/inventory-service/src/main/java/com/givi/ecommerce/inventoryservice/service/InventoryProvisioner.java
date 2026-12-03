package com.givi.ecommerce.inventoryservice.service;

import com.givi.ecommerce.inventoryservice.dto.response.InventoryResponse;
import com.givi.ecommerce.inventoryservice.repository.InventoryRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.client.*;
import org.springframework.web.server.ResponseStatusException;

@Service
public class InventoryProvisioner {
    private final JdbcTemplate jdbc;
    private final InventoryRepository inventory;
    private final InventoryService service;
    private final RestClient products;
    public InventoryProvisioner(JdbcTemplate jdbc,InventoryRepository inventory,InventoryService service,
            RestClient.Builder builder,HttpComponentsClientHttpRequestFactory factory,
            @Value("${services.product.base-url}") String url) {
        this.jdbc=jdbc;this.inventory=inventory;this.service=service;
        products=builder.baseUrl(url).requestFactory(factory).build();
    }
    public InventoryResponse provision(Long productId) {
        if(!inventory.existsByProductId(productId)) {
            // Verify before starting SQL work; never hold a SQL transaction across REST.
            try { products.get().uri("/api/v1/products/{id}?fresh=true",productId).retrieve().toBodilessEntity(); }
            catch(RestClientResponseException e){throw new ResponseStatusException(e.getStatusCode().value()==404?HttpStatus.NOT_FOUND:HttpStatus.SERVICE_UNAVAILABLE,"Product lookup unavailable",e);}
            catch(RestClientException e){throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Product lookup unavailable",e);}
            jdbc.update("INSERT INTO inventory(product_id,quantity,version,created_at,updated_at) VALUES (?,0,0,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP) ON DUPLICATE KEY UPDATE product_id=product_id",productId);
        }
        return service.getInventoryByProductId(productId);
    }
}
