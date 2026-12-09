package com.shopflow.dto;

import com.shopflow.entity.CancellationReason;
import com.shopflow.entity.OrderStatus;

import java.time.Instant;
import java.util.List;

public class OrderResponseDto {

    private int id;
    private OrderStatus status;     // serialized by name: "PLACED", "CANCELLED", ...
    private Instant cancelledAt;    // null unless CANCELLED
    private CancellationReason cancelReason;    // null unless CANCELLED
    private List<OrderItemResponseDTO> items;

    public OrderResponseDto(int id, OrderStatus status, Instant cancelledAt, CancellationReason cancelReason,
                            List<OrderItemResponseDTO> items) {
        this.id = id;
        this.status = status;
        this.cancelledAt = cancelledAt;
        this.cancelReason = cancelReason;
        this.items = items;
    }

    public int getId() {
        return id;
    }

    public OrderStatus getStatus() {
        return status;
    }

    public Instant getCancelledAt() {
        return cancelledAt;
    }

    public CancellationReason getCancelReason() {
        return cancelReason;
    }

    public List<OrderItemResponseDTO> getItems() {
        return items;
    }
}
