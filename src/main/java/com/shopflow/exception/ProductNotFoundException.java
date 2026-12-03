package com.shopflow.exception;

// Mapped to 404 Not Found by GlobalExceptionHandler.
public class ProductNotFoundException extends RuntimeException {

    public ProductNotFoundException(int productId) {
        super("Product " + productId + " not found");
    }
}