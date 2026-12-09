package com.shopflow.messaging;

/**
 * The message notification-service receives when an order is cancelled.
 * <p>
 * Fields as agreed with the lead (SHOP-202): the OrderPlaced envelope plus
 * {@code eventVersion} and {@code reason}.
 * <p>
 * {@code eventVersion} is the payload's schema version. Adding an optional field is
 * compatible and keeps it at 1; removing, renaming or retyping a field is a breaking change
 * and means 2. {@code occurredAt} is the cancelledAt stored on the order, so the event and the
 * audit record agree. {@code reason} is always present: one of the
 * {@link com.shopflow.entity.CancellationReason} names, CUSTOMER_REQUEST when the caller gave none.
 */
public record OrderCancelledEvent(
        String eventId,
        String eventType,
        int eventVersion,
        String occurredAt,
        Long orderId,
        String username,
        String reason   // CUSTOMER_REQUEST | OUT_OF_STOCK | FRAUD_SUSPECTED
) {
    public static final String TYPE = "OrderCancelled";
    public static final int VERSION = 1;
}
