package com.shopflow.dto;

import com.shopflow.entity.OrderStatus;

import java.util.List;

public class OrderResponseDto {

    private int id;
    private OrderStatus status;   // serialized by name: "PLACED", "CANCELLED", ...
    private List<OrderItemResponseDTO> items;

    public OrderResponseDto(int id, OrderStatus status, List<OrderItemResponseDTO> items) {
        this.id = id;
        this.status = status;
        this.items = items;
    }

    public int getId() {
        return id;
    }

    public OrderStatus getStatus() {
        return status;
    }

    public List<OrderItemResponseDTO> getItems() {
        return items;
    }
}