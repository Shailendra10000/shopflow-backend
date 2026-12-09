package com.shopflow.entity;

/**
 * Why an order was cancelled (SHOP-202). Stored on the order, returned in order responses and
 * sent as {@code reason} in the OrderCancelled event - always as the name, e.g. "OUT_OF_STOCK".
 * <p>
 * Optional on the request; {@link #DEFAULT} when not given.
 * <p>
 * Adding a value is a compatible change for the event (consumers should treat an unknown value
 * like CUSTOMER_REQUEST); renaming or removing one is breaking and needs eventVersion 2.
 */
public enum CancellationReason {
    CUSTOMER_REQUEST,
    OUT_OF_STOCK,
    FRAUD_SUSPECTED;

    public static final CancellationReason DEFAULT = CUSTOMER_REQUEST;

    /**
     * Reads the value stored in orders.cancel_reason.
     * <p>
     * For a short time the cancel endpoint took a free-text reason, so production has rows holding
     * text like "Ordered the wrong size". Every one of those cancels came through the customer
     * endpoint, so CUSTOMER_REQUEST is the truthful reading of them - and failing instead would
     * turn every read of that customer's orders into a 500.
     *
     * @return null for an order that was never cancelled
     */
    public static CancellationReason fromStored(String stored) {
        if (stored == null) {
            return null;
        }
        try {
            return valueOf(stored);
        } catch (IllegalArgumentException legacyFreeText) {
            return CUSTOMER_REQUEST;
        }
    }
}
