package com.shopflow.service;

import com.shopflow.client.InventoryClient;
import com.shopflow.dto.OrderItemRequestDTO;
import com.shopflow.entity.Order;
import com.shopflow.entity.OrderItem;
import com.shopflow.entity.Product;
import com.shopflow.entity.User;
import com.shopflow.messaging.OrderEventPublisher;          // NEW
import com.shopflow.repository.OrderRepository;
import com.shopflow.repository.ProductRepository;
import com.shopflow.repository.UserRepository;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

@Service
public class OrderService {

    private OrderRepository orderRepository;
    private ProductRepository productRepository;
    private UserRepository userRepository;
    private InventoryClient inventoryClient;
    private OrderEventPublisher orderEventPublisher;         // NEW

    public OrderService(OrderRepository orderRepository,
                        ProductRepository productRepository,
                        UserRepository userRepository,
                        InventoryClient inventoryClient,
                        OrderEventPublisher orderEventPublisher) {   // NEW
        this.orderRepository = orderRepository;
        this.productRepository = productRepository;
        this.userRepository = userRepository;
        this.inventoryClient = inventoryClient;
        this.orderEventPublisher = orderEventPublisher;      // NEW
    }

    public Order createOrder(List<OrderItemRequestDTO> itemRequests, String username) {
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new RuntimeException("User not found: " + username));

        Order order = new Order();
        order.setUser(user);

        List<OrderItem> orderItems = new ArrayList<>();
        for (OrderItemRequestDTO itemRequest : itemRequests) {
            Product product = productRepository.findById(itemRequest.getProductId())
                    .orElseThrow(() -> new RuntimeException("Product not found: " + itemRequest.getProductId()));

            int available = inventoryClient.getStock(product.getId());
            if (available < itemRequest.getQuantity()) {
                throw new RuntimeException("Not enough stock for: " + product.getName());
            }

            OrderItem orderItem = new OrderItem(order, product, itemRequest.getQuantity());
            orderItems.add(orderItem);
        }

        order.setOrderItems(orderItems);

        Order saved = orderRepository.save(order);           // CHANGED: keep the saved order
        orderEventPublisher.orderPlaced(saved);              // NEW: publish the event
        return saved;
    }

    public List<Order> getAllOrders() {
        return orderRepository.findAllWithProducts();
    }

    public List<Order> getOrdersForUser(String username) {
        return orderRepository.findByUsernameWithProducts(username);
    }
}