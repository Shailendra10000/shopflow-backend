package com.shopflow.messaging;

import com.shopflow.entity.Order;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.UUID;

@Component
public class OrderEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(OrderEventPublisher.class);   // NEW

    private static final String TOPIC = "order-placed";

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;
    private final String orderCancelledTopic;

    public OrderEventPublisher(KafkaTemplate<String, String> kafkaTemplate,
                               ObjectMapper objectMapper,
                               // Configurable because the name is provisional (SHOP-202): it
                               // can follow the team's event standard without a code change.
                               @Value("${shopflow.events.order-cancelled.topic:order-cancelled}")
                               String orderCancelledTopic) {
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
        this.orderCancelledTopic = orderCancelledTopic;
    }

    public void orderPlaced(Order order) {
        OrderPlacedEvent event = new OrderPlacedEvent(
                UUID.randomUUID().toString(),
                "OrderPlaced",
                Instant.now().toString(),
                (long) order.getId(),
                order.getUser().getUsername()
        );

        String json = objectMapper.writeValueAsString(event);

        kafkaTemplate.send(TOPIC, String.valueOf(order.getId()), json)            // CHANGED
                .whenComplete((result, error) -> {
                    if (error != null) {
                        log.error("Failed to publish OrderPlaced for order {}", order.getId(), error);
                    } else {
                        var meta = result.getRecordMetadata();
                        log.info("Published OrderPlaced for order {} (eventId {}) to lane {} at position {}",
                                order.getId(), event.eventId(), meta.partition(), meta.offset());
                    }
                });
    }

    /**
     * Tells notification-service an order was cancelled. Called by {@link OrderCancelledListener}
     * after the cancellation has committed - never call it from inside a transaction.
     * <p>
     * Keyed by order id, like OrderPlaced, so both events for one order land on the same
     * partition and a consumer sees them in order.
     */
    public void orderCancelled(OrderCancellation cancellation) {
        int orderId = cancellation.orderId();
        OrderCancelledEvent event = new OrderCancelledEvent(
                UUID.randomUUID().toString(),
                OrderCancelledEvent.TYPE,
                OrderCancelledEvent.VERSION,
                cancellation.cancelledAt().toString(),
                (long) orderId,
                cancellation.username(),
                cancellation.reason().name()
        );

        String json = objectMapper.writeValueAsString(event);

        kafkaTemplate.send(orderCancelledTopic, String.valueOf(orderId), json)
                .whenComplete((result, error) -> {
                    if (error != null) {
                        log.error("Failed to publish OrderCancelled for order {}", orderId, error);
                    } else {
                        var meta = result.getRecordMetadata();
                        log.info("Published OrderCancelled for order {} (eventId {}) to lane {} at position {}",
                                orderId, event.eventId(), meta.partition(), meta.offset());
                    }
                });
    }
}