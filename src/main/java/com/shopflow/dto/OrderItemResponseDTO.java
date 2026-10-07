package com.shopflow.dto;

public class OrderItemResponseDTO {

    private ProductResponseDTO product;
    private int quantity;

    public OrderItemResponseDTO(ProductResponseDTO product, int quantity) {
        this.product = product;
        this.quantity = quantity;
    }

    public ProductResponseDTO getProduct() {
        return product;
    }

    public int getQuantity() {
        return quantity;
    }
}