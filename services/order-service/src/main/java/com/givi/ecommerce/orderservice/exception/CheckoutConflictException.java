package com.givi.ecommerce.orderservice.exception;

public class CheckoutConflictException extends RuntimeException {
    private final String state;
    public CheckoutConflictException(String state,String message){super(message);this.state=state;}
    public String getState(){return state;}
}
