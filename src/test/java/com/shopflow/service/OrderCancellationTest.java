package com.shopflow.service;

import com.shopflow.client.InventoryClient;
import com.shopflow.entity.CancellationReason;
import com.shopflow.entity.Order;
import com.shopflow.entity.OrderItem;
import com.shopflow.entity.OrderStatus;
import com.shopflow.entity.Product;
import com.shopflow.entity.User;
import com.shopflow.exception.OrderNotCancellableException;
import com.shopflow.exception.OrderNotFoundException;
import com.shopflow.messaging.OrderCancellation;
import com.shopflow.messaging.OrderEventPublisher;
import com.shopflow.repository.OrderRepository;
import com.shopflow.repository.ProductRepository;
import com.shopflow.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * The rules of cancelling an order (SHOP-202), checked without a database or a broker.
 * <p>
 * What these cannot prove is the behaviour that depends on real infrastructure - that two
 * truly concurrent cancels are separated by {@code @Version}, and that the notification waits
 * for the commit. Those are in OrderCancellationConcurrencyTest, against PostgreSQL.
 */
@ExtendWith(MockitoExtension.class)
class OrderCancellationTest {

    private static final int ORDER_ID = 42;
    private static final String OWNER = "alice";
    private static final String SOMEONE_ELSE = "mallory";
    private static final CancellationReason REASON = CancellationReason.OUT_OF_STOCK;

    @Mock private OrderRepository orderRepository;
    @Mock private ProductRepository productRepository;
    @Mock private UserRepository userRepository;
    @Mock private InventoryClient inventoryClient;
    @Mock private OrderEventPublisher orderEventPublisher;
    @Mock private ApplicationEventPublisher applicationEventPublisher;

    private OrderService orderService;
    private Product product;
    private Order order;

    @BeforeEach
    void setUp() {
        orderService = new OrderService(orderRepository, productRepository, userRepository,
                inventoryClient, orderEventPublisher, applicationEventPublisher);

        // State after a 3-unit order was placed: 10 in stock, 3 taken.
        product = new Product("widget", 9.99);
        product.increaseStock(7);

        order = new Order();
        ReflectionTestUtils.setField(order, "id", ORDER_ID);
        order.setUser(new User(OWNER, "irrelevant-hash", "Customer"));
        order.setOrderItems(List.of(new OrderItem(order, product, 3)));
    }

    /** The repository query is owner-scoped, so "found" means "found AND theirs". */
    private void ownerCanSee(Order o) {
        given(orderRepository.findByIdAndUsernameWithProducts(ORDER_ID, OWNER)).willReturn(Optional.of(o));
    }

    @Test
    void theOwnerCanCancelAPlacedOrder() {
        ownerCanSee(order);

        // Truncated like the service truncates cancelledAt, or a same-microsecond cancel
        // would look earlier than "before".
        Instant before = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Order cancelled = orderService.cancelOrder(ORDER_ID, OWNER, REASON);

        assertThat(cancelled.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        // The audit record: why, and when.
        assertThat(cancelled.getCancelReason()).isEqualTo(REASON);
        assertThat(cancelled.getCancelledAt()).isBetween(before, Instant.now());
        assertThat(product.getStock()).as("the 3 units go back on the shelf").isEqualTo(10);
        verify(orderRepository).saveAndFlush(order);

        // Raised for the after-commit listener - not sent to Kafka directly from here - and
        // carrying the same reason and timestamp that were stored, so event and record agree.
        verify(applicationEventPublisher).publishEvent(
                new OrderCancellation(ORDER_ID, OWNER, REASON, cancelled.getCancelledAt()));
        verifyNoInteractions(orderEventPublisher);
    }

    @Test
    void noReasonMeansCustomerRequest() {
        ownerCanSee(order);

        orderService.cancelOrder(ORDER_ID, OWNER, null);

        assertThat(order.getCancelReason()).isEqualTo(CancellationReason.CUSTOMER_REQUEST);
        verify(applicationEventPublisher).publishEvent(new OrderCancellation(
                ORDER_ID, OWNER, CancellationReason.CUSTOMER_REQUEST, order.getCancelledAt()));
    }

    @Test
    void aSecondCancelDoesNotOverwriteTheOriginalReasonOrTime() {
        ownerCanSee(order);
        orderService.cancelOrder(ORDER_ID, OWNER, REASON);
        Instant firstCancelledAt = order.getCancelledAt();

        assertThatThrownBy(() -> orderService.cancelOrder(ORDER_ID, OWNER, CancellationReason.FRAUD_SUSPECTED))
                .isInstanceOf(OrderNotCancellableException.class);

        assertThat(order.getCancelReason()).isEqualTo(REASON);
        assertThat(order.getCancelledAt()).isEqualTo(firstCancelledAt);
    }

    @Test
    void anotherCustomersOrderIsReportedAsNotFound() {
        // The owner-scoped query finds nothing for a different user, whether or not the id exists.
        given(orderRepository.findByIdAndUsernameWithProducts(ORDER_ID, SOMEONE_ELSE)).willReturn(Optional.empty());

        assertThatThrownBy(() -> orderService.cancelOrder(ORDER_ID, SOMEONE_ELSE, REASON))
                .isInstanceOf(OrderNotFoundException.class);

        assertThat(order.getStatus()).isEqualTo(OrderStatus.PLACED);
        assertThat(order.getCancelReason()).isNull();
        assertThat(order.getCancelledAt()).isNull();
        assertThat(product.getStock()).isEqualTo(7);
        verify(orderRepository, never()).saveAndFlush(any());
        verifyNoInteractions(applicationEventPublisher);
    }

    @Test
    void anUnknownOrderIsReportedAsNotFound() {
        given(orderRepository.findByIdAndUsernameWithProducts(999, OWNER)).willReturn(Optional.empty());

        assertThatThrownBy(() -> orderService.cancelOrder(999, OWNER, REASON))
                .isInstanceOf(OrderNotFoundException.class);
        verifyNoInteractions(applicationEventPublisher);
    }

    @Test
    void aCancelledOrderCannotBeCancelledAgain() {
        ownerCanSee(order);
        orderService.cancelOrder(ORDER_ID, OWNER, REASON);
        assertThat(product.getStock()).isEqualTo(10);

        assertThatThrownBy(() -> orderService.cancelOrder(ORDER_ID, OWNER, REASON))
                .isInstanceOf(OrderNotCancellableException.class)
                .hasMessageContaining("already cancelled");

        assertThat(product.getStock()).as("stock must not be restored a second time").isEqualTo(10);
        // Exactly the one save and one notification from the first, successful cancel.
        verify(orderRepository).saveAndFlush(order);
        verify(applicationEventPublisher).publishEvent(any(OrderCancellation.class));
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = {"SHIPPED", "DELIVERED"})
    void anOrderThatHasShippedCannotBeCancelled(OrderStatus status) {
        // No status setter exists on purpose; set it as a future fulfilment flow would.
        ReflectionTestUtils.setField(order, "status", status);
        ownerCanSee(order);

        assertThatThrownBy(() -> orderService.cancelOrder(ORDER_ID, OWNER, REASON))
                .isInstanceOf(OrderNotCancellableException.class)
                .hasMessageContaining(status.name());

        assertThat(order.getStatus()).isEqualTo(status);
        assertThat(order.getCancelReason()).as("no audit record for a refused cancel").isNull();
        assertThat(product.getStock()).isEqualTo(7);
        verify(orderRepository, never()).saveAndFlush(any());
        verifyNoInteractions(applicationEventPublisher);
    }

    @Test
    void losingAConcurrentCancelIsAConflictAndNotifiesNobody() {
        ownerCanSee(order);
        // What Hibernate throws when another transaction bumped the version first.
        given(orderRepository.saveAndFlush(order))
                .willThrow(new ObjectOptimisticLockingFailureException(Order.class, ORDER_ID));

        assertThatThrownBy(() -> orderService.cancelOrder(ORDER_ID, OWNER, REASON))
                .isInstanceOf(OrderNotCancellableException.class)
                .hasMessageContaining("another request");

        // The in-memory stock change is discarded by the rollback the exception triggers;
        // what matters here is that no notification was raised for a cancel that did not happen.
        verifyNoInteractions(applicationEventPublisher);
    }
}
