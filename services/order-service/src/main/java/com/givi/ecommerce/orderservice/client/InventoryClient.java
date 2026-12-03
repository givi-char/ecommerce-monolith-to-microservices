package com.givi.ecommerce.orderservice.client;

import com.givi.ecommerce.orderservice.dto.InventoryResponse;
import com.givi.ecommerce.orderservice.dto.UpdateStockRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;

@Component
public class InventoryClient {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(InventoryClient.class);

    private final RestClient restClient;
    @Value("${security.internal-key:}")
    private String internalKey="";

    public InventoryClient(
            @Value("${services.inventory.base-url}")
            String inventoryBaseUrl,
            RestClient.Builder builder,
            HttpComponentsClientHttpRequestFactory serviceRequestFactory
    ) {
        this.restClient = builder
                .baseUrl(inventoryBaseUrl)
                .requestFactory(serviceRequestFactory)
                .build();
    }

    public InventoryResponse reduceStock(
            Long productId,
            Integer quantity
    ) {
        return updateStock(productId, quantity, "reduce");
    }

    public InventoryResponse increaseStock(
            Long productId,
            Integer quantity
    ) {
        return updateStock(productId, quantity, "increase");
    }

    public InventoryResponse reserveStock(Long productId, Integer quantity, String operationId) {
        return idempotentRequest(productId, quantity, operationId, false);
    }

    public InventoryResponse cancelReservation(Long productId, Integer quantity, String operationId) {
        return idempotentRequest(productId, quantity, operationId, true);
    }

    private InventoryResponse idempotentRequest(Long productId, Integer quantity, String operationId, boolean cancel) {
        for (int attempt=0; ; attempt++) {
            try {
                var spec=restClient.put();
                if(cancel) spec.uri("/api/v1/inventory/{productId}/reservations/{operationId}/cancel",productId,operationId);
                else spec.uri("/api/v1/inventory/{productId}/reduce",productId).header("Idempotency-Key",operationId);
                return spec.header("X-Service-Key",internalKey).body(new UpdateStockRequest(quantity)).retrieve().body(InventoryResponse.class);
            } catch(ResourceAccessException e) {
                if(attempt>=1) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Inventory operation response unavailable",e);
            } catch(RestClientResponseException e) {
                if(attempt<1 && e.getStatusCode().is5xxServerError()) continue;
                throw new ResponseStatusException(e.getStatusCode().is4xxClientError()?e.getStatusCode():HttpStatus.BAD_GATEWAY,"Inventory operation failed",e);
            }
        }
    }

    private InventoryResponse updateStock(
            Long productId,
            Integer quantity,
            String operation
    ) {
        UpdateStockRequest request =
                new UpdateStockRequest(quantity);

        try {
            return restClient.put()
                    .uri(
                            "/api/v1/inventory/{productId}/{operation}",
                            productId,
                            operation
                    )
                    .header("X-Service-Key",internalKey)
                    .body(request)
                    .retrieve()
                    .body(InventoryResponse.class);

        } catch (RestClientResponseException exception) {

            int status = exception.getStatusCode().value();

            if (status == 409) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Inventory conflict for product id: " + productId,
                        exception
                );
            }

            if (status == 404) {
                throw new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Inventory not found for product id: " + productId,
                        exception
                );
            }

            if (status == 400) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Invalid stock update request",
                        exception
                );
            }

            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Inventory Service returned an unexpected error",
                    exception
            );

        } catch (ResourceAccessException exception) {

            log.warn("Inventory {} failed for product {}: {}", operation, productId,
                    exception.getMostSpecificCause().toString());

            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Cannot connect to Inventory Service",
                    exception
            );

        } catch (RestClientException exception) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Could not process Inventory Service response",
                    exception
            );
        }
    }
}
