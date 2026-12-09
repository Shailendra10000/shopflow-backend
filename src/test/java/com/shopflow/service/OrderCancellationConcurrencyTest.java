package com.shopflow.service;

import com.shopflow.client.InventoryClient;
import com.shopflow.dto.OrderItemRequestDTO;
import com.shopflow.entity.CancellationReason;
import com.shopflow.entity.Order;
import com.shopflow.entity.OrderStatus;
import com.shopflow.entity.Product;
import com.shopflow.entity.User;
import com.shopflow.exception.OrderNotCancellableException;
import com.shopflow.messaging.OrderCancellation;
import com.shopflow.messaging.OrderEventPublisher;
import com.shopflow.repository.OrderRepository;
import com.shopflow.repository.ProductRepository;
import com.shopflow.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * The cancellation guarantees that only real infrastructure can prove (SHOP-202):
 * <ul>
 *   <li>two simultaneous cancels restore stock once - the {@code @Version} check is done by
 *       PostgreSQL, so a mocked repository would test nothing;</li>
 *   <li>the OrderCancelled notification is sent after commit, and never for a cancel that
 *       failed - the real {@code OrderCancelledListener} runs here, only Kafka is mocked.</li>
 * </ul>
 * Needs PostgreSQL, like OrderIdempotencyTest: CI provides one, locally DB_URL/DB_PASSWORD.
 */
@SpringBootTest
class OrderCancellationConcurrencyTest {

    @MockitoBean
    private OrderEventPublisher orderEventPublisher;

    @MockitoBean
    private InventoryClient inventoryClient;

    @Autowired private OrderService orderService;
    @Autowired private OrderPlacementService placementService;
    @Autowired private OrderRepository orderRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private JdbcTemplate jdbcTemplate;

    private static final CancellationReason REASON = CancellationReason.OUT_OF_STOCK;

    private String username;
    private int productId;
    private int orderId;

    @BeforeEach
    void placeAnOrder() {
        given(inventoryClient.getStock(anyInt())).willReturn(1_000);

        username = "cancel-" + UUID.randomUUID().toString().substring(0, 8);
        userRepository.save(new User(username, "irrelevant-hash", "Customer"));

        Product product = new Product("cancel-widget", 4.50);
        product.increaseStock(10);
        productId = productRepository.save(product).getId();

        OrderItemRequestDTO item = new OrderItemRequestDTO();
        item.setProductId(productId);
        item.setQuantity(3);
        orderId = placementService.place(List.of(item), username, null).order().getId();

        assertThat(stock()).as("precondition: the order took 3 units").isEqualTo(7);
    }

    private int stock() {
        return productRepository.findById(productId).orElseThrow().getStock();
    }

    @Test
    void aCancelledOrderReadsBackAsCancelledWithItsStockReturned() {
        orderService.cancelOrder(orderId, username, REASON);

        Order stored = orderRepository.findByIdWithProducts(orderId).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        // The audit columns survive the round trip through PostgreSQL.
        assertThat(stored.getCancelReason()).isEqualTo(REASON);
        assertThat(stored.getCancelledAt()).isNotNull();
        assertThat(stock()).isEqualTo(10);

        // Sent by the after-commit listener, with exactly what was stored. Compared exactly:
        // the service truncates to microseconds so the database cannot round it differently.
        ArgumentCaptor<OrderCancellation> sent = ArgumentCaptor.forClass(OrderCancellation.class);
        verify(orderEventPublisher, times(1)).orderCancelled(sent.capture());
        assertThat(sent.getValue().orderId()).isEqualTo(orderId);
        assertThat(sent.getValue().username()).isEqualTo(username);
        assertThat(sent.getValue().reason()).isEqualTo(REASON);
        assertThat(sent.getValue().cancelledAt()).isEqualTo(stored.getCancelledAt());
    }

    @Test
    void aRefusedCancelSendsNoNotification() {
        orderService.cancelOrder(orderId, username, REASON);

        assertThatThrownBy(() -> orderService.cancelOrder(orderId, username, REASON))
                .isInstanceOf(OrderNotCancellableException.class);

        verify(orderEventPublisher, times(1)).orderCancelled(any(OrderCancellation.class));
        assertThat(stock()).isEqualTo(10);
    }

    @Test
    void anotherCustomerCannotCancelAndNothingIsSent() {
        String other = "cancel-other-" + UUID.randomUUID().toString().substring(0, 8);
        userRepository.save(new User(other, "irrelevant-hash", "Customer"));

        assertThatThrownBy(() -> orderService.cancelOrder(orderId, other, REASON))
                .isInstanceOf(com.shopflow.exception.OrderNotFoundException.class);

        assertThat(orderRepository.findByIdWithProducts(orderId).orElseThrow().getStatus())
                .isEqualTo(OrderStatus.PLACED);
        assertThat(stock()).isEqualTo(7);
        verify(orderEventPublisher, never()).orderCancelled(any());
    }

    /**
     * Production briefly stored free-text reasons before the enum existed. Reading such a row must
     * not fail - otherwise every request that loads that customer's orders becomes a 500.
     */
    @Test
    void anOrderCancelledWithALegacyFreeTextReasonStillLoads() {
        jdbcTemplate.update(
                "UPDATE orders SET status = 'CANCELLED', cancelled_at = now(), cancel_reason = ? WHERE id = ?",
                "Ordered the wrong size", orderId);

        Order legacy = orderRepository.findByIdWithProducts(orderId).orElseThrow();

        assertThat(legacy.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(legacy.getCancelReason()).isEqualTo(CancellationReason.CUSTOMER_REQUEST);
        assertThat(orderRepository.findByUsernameWithProducts(username))
                .as("the customer's order list loads too")
                .hasSize(1);
    }

    /**
     * Both requests are released at the same instant. Whichever way the race falls - the second
     * reads CANCELLED, or both read PLACED and the version check rejects one - exactly one cancel
     * may succeed, the stock may come back exactly once, and exactly one notification may go out.
     */
    @Test
    void twoSimultaneousCancelsRestoreStockOnce() throws Exception {
        CountDownLatch startGate = new CountDownLatch(1);
        Callable<Boolean> cancel = () -> {
            startGate.await();
            orderService.cancelOrder(orderId, username, REASON);
            return true;
        };

        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Throwable> failures = new ArrayList<>();
        int succeeded = 0;
        try {
            Future<Boolean> a = pool.submit(cancel);
            Future<Boolean> b = pool.submit(cancel);
            startGate.countDown();
            for (Future<Boolean> f : List.of(a, b)) {
                try {
                    f.get();
                    succeeded++;
                } catch (ExecutionException e) {
                    failures.add(e.getCause());
                }
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(succeeded).as("exactly one cancel wins").isEqualTo(1);
        assertThat(failures).singleElement().isInstanceOf(OrderNotCancellableException.class);
        assertThat(stock()).as("stock restored once, not twice").isEqualTo(10);
        assertThat(orderRepository.findByIdWithProducts(orderId).orElseThrow().getStatus())
                .isEqualTo(OrderStatus.CANCELLED);
        verify(orderEventPublisher, times(1)).orderCancelled(any(OrderCancellation.class));
    }
}
