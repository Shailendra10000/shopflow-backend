package com.shopflow.exception;

// Mapped to 409 Conflict by GlobalExceptionHandler:
// the request is valid, but it conflicts with the current state (not enough stock).
public class InsufficientStockException extends RuntimeException {

    public InsufficientStockException(String productName, int requested, int available) {
        super("Not enough stock for " + productName
                + " (requested " + requested + ", available " + available + ")");
    }
}