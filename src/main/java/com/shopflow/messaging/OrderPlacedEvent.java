package com.shopflow.messaging;

public record OrderPlacedEvent(
        String eventId,
        String eventType,
        String occurredAt,
        Long orderId,
        String username
) {}