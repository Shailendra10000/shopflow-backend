package com.shopflow.dto;

import java.util.List;

public class OrderResponseDto {

    private int id;
    private List<OrderItemResponseDTO> items;

    public OrderResponseDto(int id, List<OrderItemResponseDTO> items) {
        this.id = id;
        this.items = items;
    }

    public int getId() {
        return id;
    }

    public List<OrderItemResponseDTO> getItems() {
        return items;
    }
}