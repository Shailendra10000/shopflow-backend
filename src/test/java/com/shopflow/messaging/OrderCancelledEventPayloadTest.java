package com.shopflow.messaging;

import com.shopflow.entity.CancellationReason;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * Pins the OrderCancelled message notification-service consumes (SHOP-202): its topic, key and
 * exact fields. A change that breaks this test is a change to the consumer contract - if it is
 * not backwards-compatible, eventVersion has to go up with it.
 */
class OrderCancelledEventPayloadTest {

    private final ObjectMapper objectMapper = JsonMapper.builder().build();

    @Test
    @SuppressWarnings("unchecked")
    void theEventCarriesTheAgreedFields() {
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        given(kafka.send(anyString(), anyString(), anyString()))
                .willReturn(new CompletableFuture<SendResult<String, String>>());   // never completes: no broker
        OrderEventPublisher publisher = new OrderEventPublisher(kafka, objectMapper, "order-cancelled");

        Instant cancelledAt = Instant.parse("2026-12-09T10:15:30Z");
        publisher.orderCancelled(new OrderCancellation(42, "alice", CancellationReason.FRAUD_SUSPECTED, cancelledAt));

        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        verify(kafka).send(eq("order-cancelled"), eq("42"), json.capture());   // keyed by order id

        JsonNode event = objectMapper.readTree(json.getValue());
        assertThat(event.propertyNames()).containsExactlyInAnyOrder(
                "eventId", "eventType", "eventVersion", "occurredAt", "orderId", "username", "reason");
        assertThat(event.get("eventType").asString()).isEqualTo("OrderCancelled");
        assertThat(event.get("eventVersion").isInt()).as("eventVersion is an integer").isTrue();
        assertThat(event.get("eventVersion").asInt()).isEqualTo(1);
        assertThat(event.get("occurredAt").asString())
                .as("occurredAt is the cancelledAt stored on the order")
                .isEqualTo("2026-12-09T10:15:30Z");
        assertThat(event.get("orderId").asLong()).isEqualTo(42L);
        assertThat(event.get("username").asString()).isEqualTo("alice");
        assertThat(event.get("reason").asString()).as("the enum name, not a label").isEqualTo("FRAUD_SUSPECTED");
        assertThat(event.get("eventId").asString()).isNotBlank();
    }

    @Test
    @SuppressWarnings("unchecked")
    void theTopicComesFromConfiguration() {
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        given(kafka.send(anyString(), anyString(), anyString()))
                .willReturn(new CompletableFuture<SendResult<String, String>>());
        OrderEventPublisher publisher = new OrderEventPublisher(kafka, objectMapper, "orders.cancelled.v1");

        publisher.orderCancelled(new OrderCancellation(7, "bob", CancellationReason.CUSTOMER_REQUEST, Instant.now()));

        verify(kafka).send(eq("orders.cancelled.v1"), eq("7"), anyString());
    }
}
