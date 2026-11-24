package com.shopflow.messaging;

import com.shopflow.entity.Order;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.UUID;

@Component
public class OrderEventPublisher {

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
        kafkaTemplate.send(TOPIC, String.valueOf(order.getId()), json);
    }
}