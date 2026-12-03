package com.shopflow.controller;

import com.shopflow.dto.OrderItemResponseDTO;
import com.shopflow.dto.OrderRequestDto;
import com.shopflow.dto.OrderResponseDto;
import com.shopflow.dto.ProductResponseDTO;
import com.shopflow.entity.Order;
import com.shopflow.security.CurrentUser;
import com.shopflow.service.OrderService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping("/orders")
    public ResponseEntity<OrderResponseDto> createOrder(
            @Valid @RequestBody OrderRequestDto request,
            Authentication authentication) {
        Order order = orderService.createOrder(request.getItems(), authentication.getName());
        return ResponseEntity.status(HttpStatus.CREATED).body(toResponseDto(order));
    }

    @GetMapping("/orders")
    public ResponseEntity<List<OrderResponseDto>> getAllOrders() {
        List<Order> allOrders = orderService.getAllOrders();
        List<OrderResponseDto> response = allOrders.stream()
                .map(this::toResponseDto)
                .toList();
        return ResponseEntity.ok(response);
    }

    @GetMapping("/orders/my")                                                      // NEW
    public ResponseEntity<List<OrderResponseDto>> getMyOrders(Authentication authentication) {   // NEW
        List<Order> myOrders = orderService.getOrdersForUser(authentication.getName());          // NEW
        List<OrderResponseDto> response = myOrders.stream()                        // NEW
                .map(this::toResponseDto)                                          // NEW
                .toList();                                                         // NEW
        return ResponseEntity.ok(response);                                        // NEW
    }                                                                              // NEW

    private OrderResponseDto toResponseDto(Order order) {
        List<OrderItemResponseDTO> items = order.getOrderItems().stream()
                .map(oi -> new OrderItemResponseDTO(
                        new ProductResponseDTO(oi.getProduct().getId(), oi.getProduct().getName(), oi.getProduct().getPrice()),
                        oi.getQuantity(),
                        oi.getUnitPrice()
                )).toList();

        return new OrderResponseDto(order.getId(), items);
    }

    @GetMapping("/orders/{id}")
    public ResponseEntity<OrderResponseDto> getOrderById(@PathVariable Integer id,
                                                         Authentication authentication) {
        return orderService.findOrderVisibleTo(id, CurrentUser.from(authentication))
                .map(order -> ResponseEntity.ok(toResponseDto(order)))   // visible → 200
                .orElse(ResponseEntity.notFound().build());               // missing or not yours → 404
    }
}