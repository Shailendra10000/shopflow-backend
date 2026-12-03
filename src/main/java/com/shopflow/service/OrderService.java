package com.shopflow.service;

import com.shopflow.client.InventoryClient;
import com.shopflow.dto.OrderItemRequestDTO;
import com.shopflow.entity.Order;
import com.shopflow.entity.OrderItem;
import com.shopflow.entity.Product;
import com.shopflow.entity.User;
import com.shopflow.exception.InsufficientStockException;
import com.shopflow.exception.ProductNotFoundException;
import com.shopflow.messaging.OrderEventPublisher;
import com.shopflow.repository.OrderRepository;
import com.shopflow.repository.ProductRepository;
import com.shopflow.repository.UserRepository;
import com.shopflow.security.CurrentUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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

    public OrderService(OrderRepository orderRepository,
                        ProductRepository productRepository,
                        UserRepository userRepository,
                        InventoryClient inventoryClient,
                        OrderEventPublisher orderEventPublisher) {
        this.orderRepository = orderRepository;
        this.productRepository = productRepository;
        this.userRepository = userRepository;
        this.inventoryClient = inventoryClient;
        this.orderEventPublisher = orderEventPublisher;
    }

    public Order createOrder(List<OrderItemRequestDTO> itemRequests, String username) {
        // The token was valid, so a missing user means our data is inconsistent (e.g. user deleted
        // after login). That's unexpected -> IllegalStateException -> 500, and it gets logged.
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new IllegalStateException("Authenticated user not found: " + username));

        Order order = new Order();
        order.setUser(user);

        List<OrderItem> orderItems = new ArrayList<>();
        for (OrderItemRequestDTO itemRequest : itemRequests) {
            Product product = productRepository.findById(itemRequest.getProductId())
                    .orElseThrow(() -> new ProductNotFoundException(itemRequest.getProductId()));   // CHANGED: 404

            int available = inventoryClient.getStock(product.getId());
            if (available < itemRequest.getQuantity()) {
                throw new InsufficientStockException(                                         // CHANGED: 409
                        product.getName(), itemRequest.getQuantity(), available);
            }

            orderItems.add(new OrderItem(order, product, itemRequest.getQuantity()));
        }

        order.setOrderItems(orderItems);

        Order saved = orderRepository.save(order);
        orderEventPublisher.orderPlaced(saved);
        return saved;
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