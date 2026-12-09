package com.shopflow.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Body of POST /orders/{id}/cancel. The reason is required: it is kept on the order for audit
 * and passed to notification-service in the OrderCancelled event.
 */
public class CancelOrderRequestDTO {

    /** Matches the cancel_reason column length on Order. */
    public static final int MAX_REASON_LENGTH = 500;

    @NotBlank(message = "A cancellation reason is required")
    @Size(max = MAX_REASON_LENGTH, message = "The cancellation reason must be at most 500 characters")
    private String reason;

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }
}
