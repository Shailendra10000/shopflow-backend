package com.shopflow.entity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** How orders.cancel_reason is written and read back (SHOP-202). */
class CancellationReasonTest {

    @ParameterizedTest
    @EnumSource(CancellationReason.class)
    void everyReasonRoundTripsThroughTheOrderByName(CancellationReason reason) {
        Order order = new Order();
        order.setOrderItems(List.of());
        order.cancel(reason, Instant.now());

        assertThat(order.getCancelReason()).isEqualTo(reason);
        assertThat(CancellationReason.fromStored(reason.name())).isEqualTo(reason);
    }

    @Test
    void anOrderThatWasNeverCancelledHasNoReason() {
        assertThat(new Order().getCancelReason()).isNull();
        assertThat(CancellationReason.fromStored(null)).isNull();
    }

    /** Rows written while the reason was free text, plus near-misses of the real names. */
    @ParameterizedTest
    @ValueSource(strings = {"Ordered the wrong size", "", "out_of_stock", "FRAUD"})
    void anythingElseStoredIsReadAsACustomerRequestRatherThanFailing(String legacy) {
        assertThat(CancellationReason.fromStored(legacy)).isEqualTo(CancellationReason.CUSTOMER_REQUEST);
    }
}
