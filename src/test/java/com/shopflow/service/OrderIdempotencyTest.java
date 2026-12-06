package com.shopflow.service;

import com.shopflow.client.InventoryClient;
import com.shopflow.dto.OrderItemRequestDTO;
import com.shopflow.entity.Product;
import com.shopflow.entity.User;
import com.shopflow.exception.IdempotencyKeyReusedException;
import com.shopflow.exception.InvalidIdempotencyKeyException;
import com.shopflow.messaging.OrderEventPublisher;
import com.shopflow.repository.OrderRepository;
import com.shopflow.repository.ProductRepository;
import com.shopflow.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Proves POST /orders is safe to retry.
 * <p>
 * Needs a real PostgreSQL, because the guarantee being tested IS the unique constraint: an
 * in-memory substitute with different constraint behaviour, or a mocked repository, would test
 * the Java and skip the part that actually prevents the duplicate. CI provides one as a service
 * container; locally, DB_URL/DB_PASSWORD point at any throwaway database.
 * <p>
 * Kafka is mocked out. The broker is irrelevant to idempotency, and without one KafkaTemplate
 * blocks on metadata for max.block.ms before failing. Mocking it also lets the tests assert
 * something they otherwise could not: that a replay does NOT publish a second event.
 */
@SpringBootTest
class OrderIdempotencyTest {

    @MockitoBean
    private OrderEventPublisher orderEventPublisher;

    /**
     * createOrder pre-checks stock against inventory-service over HTTP. There is no such
     * service in a test, and the real client would spend its retry budget before the circuit
     * breaker turned the failure into a 503 - so every test here would fail for a reason that
     * has nothing to do with idempotency.
     */
    @MockitoBean
    private InventoryClient inventoryClient;

    @Autowired
    private OrderPlacementService placementService;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private OrderRepository orderRepository;

    private String username;
    private int productId;

    @BeforeEach
    void seed() {
        // The external pre-check always passes, so the only thing that can refuse an order
        // here is our own stock or the idempotency constraint.
        given(this.inventoryClient.getStock(anyInt())).willReturn(1_000);

        // Unique per test so runs do not collide, here or in a shared database.
        this.username = "idem-" + UUID.randomUUID().toString().substring(0, 8);
        this.userRepository.save(new User(this.username, "irrelevant-hash", "Customer"));

        Product product = new Product("test-widget", 9.99);
        product.increaseStock(100);
        this.productId = this.productRepository.save(product).getId();
    }

    private List<OrderItemRequestDTO> oneItem(int quantity) {
        OrderItemRequestDTO item = new OrderItemRequestDTO();
        item.setProductId(this.productId);
        item.setQuantity(quantity);
        return List.of(item);
    }

    @Test
    void withoutAKeyTheSameRequestPlacesTwoSeparateOrders() {
        var first = this.placementService.place(oneItem(1), this.username, null);
        var second = this.placementService.place(oneItem(1), this.username, null);

        // The documented old behaviour, kept deliberately so existing callers are unaffected.
        assertThat(second.order().getId()).isNotEqualTo(first.order().getId());
        assertThat(first.replayed()).isFalse();
        assertThat(second.replayed()).isFalse();
    }

    @Test
    void withAKeyTheSameRequestReturnsTheSameOrder() {
        String key = "checkout-" + UUID.randomUUID();

        var first = this.placementService.place(oneItem(2), this.username, key);
        var retry = this.placementService.place(oneItem(2), this.username, key);

        assertThat(first.replayed()).isFalse();
        assertThat(retry.replayed()).as("the second call must be recognised as a retry").isTrue();
        assertThat(retry.order().getId()).isEqualTo(first.order().getId());

        // The point of the whole exercise: stock was taken once, not twice.
        assertThat(this.productRepository.findById(this.productId).orElseThrow().getStock())
                .as("a retry must not take stock again")
                .isEqualTo(98);

        // And the downstream service hears about the order once.
        verify(this.orderEventPublisher, times(1)).orderPlaced(any());
    }

    @Test
    void aKeyIsScopedToItsOwnerSoItCannotFetchAnotherCustomersOrder() {
        String sharedKey = "shared-" + UUID.randomUUID();
        String otherUser = "idem-other-" + UUID.randomUUID().toString().substring(0, 8);
        this.userRepository.save(new User(otherUser, "irrelevant-hash", "Customer"));

        var mine = this.placementService.place(oneItem(1), this.username, sharedKey);
        var theirs = this.placementService.place(oneItem(1), otherUser, sharedKey);

        // Had the constraint been on the key alone, the second call would have been treated as
        // a replay and handed this customer someone else's order.
        assertThat(theirs.replayed()).isFalse();
        assertThat(theirs.order().getId()).isNotEqualTo(mine.order().getId());
        assertThat(theirs.order().getUser().getUsername()).isEqualTo(otherUser);
    }

    @Test
    void reusingAKeyForDifferentItemsIsRejectedRatherThanAnswered() {
        String key = "reused-" + UUID.randomUUID();
        this.placementService.place(oneItem(1), this.username, key);

        assertThatThrownBy(() -> this.placementService.place(oneItem(5), this.username, key))
                .isInstanceOf(IdempotencyKeyReusedException.class);
    }

    @Test
    void theOrderOfItemsDoesNotMakeItADifferentRequest() {
        Product second = new Product("test-widget-2", 1.50);
        second.increaseStock(10);
        int secondId = this.productRepository.save(second).getId();

        OrderItemRequestDTO a = new OrderItemRequestDTO();
        a.setProductId(this.productId);
        a.setQuantity(1);
        OrderItemRequestDTO b = new OrderItemRequestDTO();
        b.setProductId(secondId);
        b.setQuantity(1);

        String key = "ordering-" + UUID.randomUUID();
        var first = this.placementService.place(List.of(a, b), this.username, key);
        // Same items, listed the other way round. A fingerprint over the raw body would call
        // this a different request and reject a legitimate retry.
        var retry = this.placementService.place(List.of(b, a), this.username, key);

        assertThat(retry.replayed()).isTrue();
        assertThat(retry.order().getId()).isEqualTo(first.order().getId());
    }

    @Test
    void aMalformedKeyIsRejectedInsteadOfQuietlyIgnored() {
        assertThatThrownBy(() -> this.placementService.place(oneItem(1), this.username, "a".repeat(65)))
                .isInstanceOf(InvalidIdempotencyKeyException.class);
        assertThatThrownBy(() -> this.placementService.place(oneItem(1), this.username, "has spaces"))
                .isInstanceOf(InvalidIdempotencyKeyException.class);
    }

    /**
     * The case the in-Java lookup cannot handle on its own: both requests read "no such key"
     * before either has committed, so only the unique constraint separates them.
     */
    @Test
    void twoSimultaneousRetriesStillProduceOneOrder() throws Exception {
        String key = "race-" + UUID.randomUUID();
        Callable<Integer> place = () -> this.placementService.place(oneItem(1), this.username, key)
                .order().getId();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> a = pool.submit(place);
            Future<Integer> b = pool.submit(place);
            assertThat(a.get()).as("both callers must be given the same order").isEqualTo(b.get());
        } finally {
            pool.shutdownNow();
        }

        assertThat(this.orderRepository.findByUsernameWithProducts(this.username))
                .as("exactly one order exists for this customer")
                .hasSize(1);
        assertThat(this.productRepository.findById(this.productId).orElseThrow().getStock())
                .as("stock taken once despite two concurrent attempts")
                .isEqualTo(99);
        verify(this.orderEventPublisher, times(1)).orderPlaced(any());
    }
}
