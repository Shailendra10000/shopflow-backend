package com.shopflow.service;

import com.shopflow.client.InventoryClient;
import com.shopflow.dto.OrderItemRequestDTO;
import com.shopflow.entity.CancellationReason;
import com.shopflow.entity.Order;
import com.shopflow.entity.OrderItem;
import com.shopflow.entity.Product;
import com.shopflow.entity.User;
import com.shopflow.exception.InsufficientStockException;
import com.shopflow.exception.OrderNotCancellableException;
import com.shopflow.exception.OrderNotFoundException;
import com.shopflow.exception.ProductNotFoundException;
import com.shopflow.messaging.OrderCancellation;
import com.shopflow.messaging.OrderEventPublisher;
import com.shopflow.repository.OrderRepository;
import com.shopflow.repository.ProductRepository;
import com.shopflow.repository.UserRepository;
import com.shopflow.security.CurrentUser;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Service
public class OrderService {

    private final OrderRepository orderRepository;
    private final ProductRepository productRepository;
    private final UserRepository userRepository;
    private final InventoryClient inventoryClient;
    private final OrderEventPublisher orderEventPublisher;
    private final ApplicationEventPublisher applicationEventPublisher;

    public OrderService(OrderRepository orderRepository,
                        ProductRepository productRepository,
                        UserRepository userRepository,
                        InventoryClient inventoryClient,
                        OrderEventPublisher orderEventPublisher,
                        ApplicationEventPublisher applicationEventPublisher) {
        this.orderRepository = orderRepository;
        this.productRepository = productRepository;
        this.userRepository = userRepository;
        this.inventoryClient = inventoryClient;
        this.orderEventPublisher = orderEventPublisher;
        this.applicationEventPublisher = applicationEventPublisher;
    }

    /**
     * Creates an order and takes the stock for it, atomically.
     * <p>
     * Call this through {@link OrderPlacementService} rather than directly: when an
     * idempotency key is given, the unique constraint on (user_id, idempotency_key) is what
     * rejects a duplicate, and recovering from that rejection has to happen in a different
     * transaction from the one it rolled back.
     *
     * @param idempotencyKey     null for a request that did not supply one
     * @param requestFingerprint hash of the items, so a later replay can tell whether the key
     *                           is being reused for the same request; null when the key is
     */
    @Transactional   // NEW: order + stock changes commit together, or all roll back
    public Order createOrder(List<OrderItemRequestDTO> itemRequests,
                             String username,
                             String idempotencyKey,
                             String requestFingerprint) {
        // The token was valid, so a missing user means our data is inconsistent -> 500 + logged.
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new IllegalStateException("Authenticated user not found: " + username));

        Order order = new Order();
        order.setUser(user);
        if (idempotencyKey != null) {
            order.markIdempotent(idempotencyKey, requestFingerprint);
        }

        List<OrderItem> orderItems = new ArrayList<>();
        for (OrderItemRequestDTO itemRequest : itemRequests) {
            Product product = productRepository.findById(itemRequest.getProductId())
                    .orElseThrow(() -> new ProductNotFoundException(itemRequest.getProductId()));

            // Pre-check with inventory-service (keeps the circuit-breaker demo).
            int available = inventoryClient.getStock(product.getId());
            if (available < itemRequest.getQuantity()) {
                throw new InsufficientStockException(product.getName(), itemRequest.getQuantity(), available);
            }

            // NEW: the real stock lives in OUR products table now.
            // No save() needed: 'product' is managed by Hibernate, so the change is written
            // automatically as  UPDATE products SET stock=?, version=version+1 WHERE id=? AND version=?
            product.decreaseStock(itemRequest.getQuantity());

            orderItems.add(new OrderItem(order, product, itemRequest.getQuantity()));
        }

        order.setOrderItems(orderItems);

        // CHANGED: saveAndFlush instead of save. It sends all pending SQL NOW (order insert +
        // product updates), so a @Version conflict is detected HERE, before we publish to Kafka.
        //
        // It is also what surfaces a duplicate idempotency key: the unique constraint fires on
        // this flush as a DataIntegrityViolationException, so a retry never reaches the publish
        // below and no second OrderPlaced event is produced for one order.
        Order saved = orderRepository.saveAndFlush(order);

        orderEventPublisher.orderPlaced(saved);
        return saved;
    }

    /**
     * Cancels an order on behalf of its owner and gives its stock back, atomically.
     * <p>
     * Owner only, admins included: an order that is not this user's is reported as not found,
     * exactly as GET /orders/{id} does for a customer, so the response never reveals that
     * someone else's order id exists.
     * <p>
     * Restoring stock twice is prevented at two levels. A cancel that arrives after another
     * one committed reads CANCELLED and is refused by {@link Order#cancel()}. Two that run at
     * the same moment both read PLACED, but the order's {@code @Version} lets only one UPDATE
     * succeed; the other fails at the flush below and its whole transaction, stock included,
     * rolls back.
     * <p>
     * The notification is raised here but sent only after commit (see OrderCancelledListener),
     * so a cancel that rolls back never notifies anyone.
     *
     * @throws OrderNotFoundException       no such order, or not this user's  -> 404
     * @throws OrderNotCancellableException not PLACED, or lost a race          -> 409
     */
    @Transactional
    public Order cancelOrder(int orderId, String username, CancellationReason reason) {
        Order order = orderRepository.findByIdAndUsernameWithProducts(orderId, username)
                .orElseThrow(() -> new OrderNotFoundException(orderId));

        // Truncated to what a PostgreSQL timestamp holds. The JVM clock has sub-microsecond
        // precision and PostgreSQL rounds the extra digits away, so without this the event's
        // occurredAt and the stored cancelled_at would differ by up to a microsecond.
        order.cancel(reason, Instant.now().truncatedTo(ChronoUnit.MICROS));
        for (OrderItem item : order.getOrderItems()) {
            item.getProduct().increaseStock(item.getQuantity());
        }

        try {
            // Flush now, not at commit, so a version conflict surfaces here as an exception we
            // can turn into a meaningful 409 - and before the notification is raised.
            orderRepository.saveAndFlush(order);
        } catch (OptimisticLockingFailureException concurrentCancel) {
            throw OrderNotCancellableException.concurrentChange(orderId);
        }

        applicationEventPublisher.publishEvent(new OrderCancellation(
                orderId, username, order.getCancelReason(), order.getCancelledAt()));
        return order;
    }

    public List<Order> getAllOrders() {
        return orderRepository.findAllWithProducts();
    }

    public List<Order> getOrdersForUser(String username) {
        return orderRepository.findByUsernameWithProducts(username);
    }

    @Transactional(readOnly = true)
    public Optional<Order> findOrderVisibleTo(Integer orderId, CurrentUser user) {
        return user.isAdmin()
                ? orderRepository.findByIdWithProducts(orderId)                              // admin: any order
                : orderRepository.findByIdAndUsernameWithProducts(orderId, user.username()); // user: own only
    }
}