package com.shopflow.service;

import com.shopflow.dto.OrderItemRequestDTO;
import com.shopflow.entity.Order;
import com.shopflow.entity.OrderItem;
import com.shopflow.entity.Product;
import com.shopflow.entity.User;                                   // NEW
import com.shopflow.repository.OrderRepository;
import com.shopflow.repository.ProductRepository;
import com.shopflow.repository.UserRepository;                     // NEW
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

@Service
public class OrderService {

    private OrderRepository orderRepository;
    private ProductRepository productRepository;
    private UserRepository userRepository;                         // NEW

    public OrderService(OrderRepository orderRepository,
                        ProductRepository productRepository,
                        UserRepository userRepository) {           // NEW
        this.orderRepository = orderRepository;
        this.productRepository = productRepository;
        this.userRepository = userRepository;                      // NEW
    }

    public Order createOrder(List<OrderItemRequestDTO> itemRequests, String username) {   // NEW param
        User user = userRepository.findByUsername(username)                                // NEW
                .orElseThrow(() -> new RuntimeException("User not found: " + username));   // NEW

        Order order = new Order();
        order.setUser(user);                                       // NEW

        List<OrderItem> orderItems = new ArrayList<>();
        for (OrderItemRequestDTO itemRequest : itemRequests) {
            Product product = productRepository.findById(itemRequest.getProductId())
                    .orElseThrow(() -> new RuntimeException("Product not found: " + itemRequest.getProductId()));

            OrderItem orderItem = new OrderItem(order, product, itemRequest.getQuantity());
            orderItems.add(orderItem);
        }

        order.setOrderItems(orderItems);

        return orderRepository.save(order);
    }

    public List<Order> getAllOrders() {
        return orderRepository.findAllWithProducts();
    }

    public List<Order> getOrdersForUser(String username) {
        return orderRepository.findByUsernameWithProducts(username);
    }
}