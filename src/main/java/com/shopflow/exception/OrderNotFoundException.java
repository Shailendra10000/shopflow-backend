package com.shopflow.exception;

// Mapped to 404 Not Found by GlobalExceptionHandler.
//
// Also used when the order exists but belongs to someone else: answering 403 there would tell
// the caller that the id is real, letting them enumerate other customers' orders.
public class OrderNotFoundException extends RuntimeException {

    public OrderNotFoundException(int orderId) {
        super("Order " + orderId + " not found");
    }
}
