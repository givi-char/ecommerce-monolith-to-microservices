package com.givi.ecommerce.orderservice.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;

import java.util.List;

public class CreateOrderRequest {

    @NotEmpty(message = "Order must contain at least one item")
    @jakarta.validation.constraints.Size(max = 50, message = "An order may contain at most 50 items")
    private List<@jakarta.validation.constraints.NotNull @Valid CreateOrderItemRequest> items;

    public List<CreateOrderItemRequest> getItems() {
        return items;
    }

    public void setItems(
            List<CreateOrderItemRequest> items
    ) {
        this.items = items;
    }
}
