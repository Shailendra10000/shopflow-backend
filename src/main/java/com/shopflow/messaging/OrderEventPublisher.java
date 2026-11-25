package com.shopflow.messaging;

import com.shopflow.entity.Order;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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

    public OrderEventPublisher(KafkaTemplate<String, String> kafkaTemplate,
                               ObjectMapper objectMapper) {
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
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
}