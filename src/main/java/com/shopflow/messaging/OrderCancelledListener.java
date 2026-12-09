package com.shopflow.messaging;

import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Sends OrderCancelled only after the cancellation is committed.
 * <p>
 * If the cancel rolls back - including the loser of two concurrent cancels - this never runs,
 * so no notification goes out for a cancellation that did not happen. (OrderPlaced does not
 * have this guarantee yet; see "Known gaps" in the README.)
 * <p>
 * Still at-most-once: if the broker send fails after the commit, the event is lost and only
 * logged. A transactional outbox would close that gap.
 */
@Component
public class OrderCancelledListener {

    private final OrderEventPublisher orderEventPublisher;

    public OrderCancelledListener(OrderEventPublisher orderEventPublisher) {
        this.orderEventPublisher = orderEventPublisher;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderCancelled(OrderCancellation cancellation) {
        orderEventPublisher.orderCancelled(cancellation.orderId(), cancellation.username());
    }
}
