package com.givi.ecommerce.orderservice.exception;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

@RestControllerAdvice
public class GlobalExceptionHandler {
    @ExceptionHandler(CheckoutConflictException.class)
    public ResponseEntity<Map<String,Object>> handleCheckoutConflict(CheckoutConflictException exception){
        var response=ResponseEntity.status(409);
        if("PROCESSING".equals(exception.getState()))response.header("Retry-After","1");
        return response.body(Map.of("status",409,"state",exception.getState(),"message",exception.getMessage()));
    }
    @org.springframework.web.bind.annotation.ExceptionHandler(org.springframework.dao.DataIntegrityViolationException.class)
    public org.springframework.http.ResponseEntity<java.util.Map<String,Object>> handleDataConflict(org.springframework.dao.DataIntegrityViolationException exception) {
        return org.springframework.http.ResponseEntity.status(409).body(java.util.Map.of(
                "status",409,"error","Conflict","message","Operation conflicts with existing data"));
    }

    @ExceptionHandler(org.springframework.transaction.CannotCreateTransactionException.class)
    public ResponseEntity<Map<String, Object>> handleTransactionUnavailable(
            org.springframework.transaction.CannotCreateTransactionException exception) {
        Throwable cause = exception;
        for (int depth = 0; cause != null && depth < 10; depth++, cause = cause.getCause()) {
            if (cause instanceof java.sql.SQLTransientConnectionException) {
                return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                        .header("Retry-After", "1")
                        .body(Map.of("status", 503, "error", "Service Unavailable",
                                "message", "Database capacity is temporarily unavailable"));
            }
        }
        // Do not make configuration failures or unrelated application defects retryable.
        throw exception;
    }

    @ExceptionHandler(InventoryServiceUnavailableException.class)
    public ResponseEntity<Map<String, Object>>
    handleInventoryServiceUnavailable(
            InventoryServiceUnavailableException exception
    ) {

        Map<String, Object> response =
                new LinkedHashMap<>();

        response.put(
                "timestamp",
                LocalDateTime.now()
        );

        response.put(
                "status",
                HttpStatus.SERVICE_UNAVAILABLE.value()
        );

        response.put(
                "error",
                "Service Unavailable"
        );

        response.put(
                "message",
                exception.getMessage()
        );

        return ResponseEntity
                .status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(response);
    }

    @ExceptionHandler(OrderNotFoundException.class)
    public ResponseEntity<Map<String, Object>>
    handleOrderNotFound(
            OrderNotFoundException exception
    ) {

        Map<String, Object> response =
                new LinkedHashMap<>();

        response.put(
                "timestamp",
                LocalDateTime.now()
        );

        response.put(
                "status",
                HttpStatus.NOT_FOUND.value()
        );

        response.put(
                "error",
                "Not Found"
        );

        response.put(
                "message",
                exception.getMessage()
        );

        return ResponseEntity
                .status(HttpStatus.NOT_FOUND)
                .body(response);
    }
}
