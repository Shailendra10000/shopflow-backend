package com.shopflow.messaging;

import com.shopflow.entity.CancellationReason;

import java.time.Instant;

/**
 * In-process signal that an order was cancelled, raised inside the cancelling transaction and
 * delivered to {@link OrderCancelledListener} only once that transaction has committed.
 * <p>
 * Deliberately not the Kafka message itself: it carries plain values rather than the Order
 * entity (which is detached by the time the listener runs), and it keeps the wire format in
 * one place - {@link OrderEventPublisher} - so the service never depends on it.
 *
 * @param cancelledAt the value stored on the order; sent as the event's occurredAt
 */
public record OrderCancellation(int orderId, String username, CancellationReason reason, Instant cancelledAt) {
}
