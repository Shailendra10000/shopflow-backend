package com.shopflow.dto;

public class OrderItemResponseDTO {

    private ProductResponseDTO product;
    private int quantity;
    private Double unitPrice;   // price paid per unit at purchase time

    public OrderItemResponseDTO(ProductResponseDTO product, int quantity, Double unitPrice) {
        this.product = product;
        this.quantity = quantity;
        this.unitPrice = unitPrice;
    }

    public ProductResponseDTO getProduct() {
        return product;
    }

    public int getQuantity() {
        return quantity;
    }

    public Double getUnitPrice() {
        return unitPrice;
    }
}