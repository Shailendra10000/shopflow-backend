package com.shopflow.messaging;

/**
 * The message notification-service receives when an order is cancelled.
 * <p>
 * PROVISIONAL: same envelope as {@link OrderPlacedEvent}, pending confirmation of the team's
 * event standard and notification-service's contract (SHOP-202). If that changes the shape,
 * this record and {@link OrderEventPublisher#orderCancelled} are the only things to edit.
 */
public record OrderCancelledEvent(
        String eventId,
        String eventType,
        String occurredAt,
        Long orderId,
        String username
) {}
