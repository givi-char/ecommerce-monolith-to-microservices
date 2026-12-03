package com.givi.ecommerce.productservice.client;

import com.givi.ecommerce.productservice.dto.InventoryResponse;
import com.givi.ecommerce.productservice.exception.InventoryServiceUnavailableException;
import com.givi.ecommerce.productservice.exception.ResourceNotFoundException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;

@Component
public class InventoryClient {

    private final RestClient restClient;
    @Value("${security.internal-key:}")
    private String internalKey="";

    public void initialize(Long productId) {
        restClient.post().uri("/api/v1/inventory/{id}",productId)
                .header("X-Service-Key",internalKey).retrieve().toBodilessEntity();
    }

    public InventoryClient(
            @Value("${services.inventory.base-url}") String inventoryBaseUrl,
            RestClient.Builder builder,
            HttpComponentsClientHttpRequestFactory serviceRequestFactory
    ) {
        this.restClient = builder.baseUrl(inventoryBaseUrl)
                .requestFactory(serviceRequestFactory).build();
    }

    public InventoryResponse getInventoryByProductId(Long productId) {

        try {

            return restClient.get()
                    .uri("/api/v1/inventory/{productId}", productId)
                    .retrieve()
                    .body(InventoryResponse.class);

        } catch (HttpClientErrorException.NotFound ex) {

            throw new ResourceNotFoundException(
                    "Inventory not found for product id: " + productId
            );

        } catch (ResourceAccessException ex) {

            throw new InventoryServiceUnavailableException(
                    "Inventory Service is currently unavailable"
            );
        }
    }
}
