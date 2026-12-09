package com.shopflow.exception;

import com.shopflow.entity.OrderStatus;

// Mapped to 409 Conflict by GlobalExceptionHandler: the request is valid, but the order's
// current state does not allow it.
public class OrderNotCancellableException extends RuntimeException {

    public OrderNotCancellableException(int orderId, OrderStatus status) {
        super(status == OrderStatus.CANCELLED
                ? "Order " + orderId + " is already cancelled"
                : "Order " + orderId + " is " + status + " and can no longer be cancelled");
    }

    /** Another request changed the order while this one was cancelling it - almost always a second cancel. */
    public static OrderNotCancellableException concurrentChange(int orderId) {
        return new OrderNotCancellableException(
                "Order " + orderId + " was changed by another request at the same time; it may already be cancelled");
    }

    private OrderNotCancellableException(String message) {
        super(message);
    }
}
