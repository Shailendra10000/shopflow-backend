package com.shopflow.controller;

import com.shopflow.dto.CancelOrderRequestDTO;
import com.shopflow.dto.OrderItemResponseDTO;
import com.shopflow.dto.OrderRequestDto;
import com.shopflow.dto.OrderResponseDto;
import com.shopflow.dto.ProductResponseDTO;
import com.shopflow.entity.CancellationReason;
import com.shopflow.entity.Order;
import com.shopflow.security.CurrentUser;
import com.shopflow.service.OrderPlacementService;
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
    private final OrderPlacementService orderPlacementService;

    public OrderController(OrderService orderService, OrderPlacementService orderPlacementService) {
        this.orderService = orderService;
        this.orderPlacementService = orderPlacementService;
    }

    /**
     * Placing an order is safe to retry when the caller sends an {@code Idempotency-Key}: the
     * same key returns the same order instead of creating a second one.
     * <p>
     * The header is optional, so existing callers are unaffected - but any client that retries,
     * including a user double-clicking, should send one. A UUID per checkout attempt, kept
     * across retries of that attempt, is the usual choice.
     * <p>
     * {@code 201 Created} means the order was placed now. {@code 200 OK} with
     * {@code Idempotent-Replay: true} means this key had already placed it, and the body is
     * that original order. Clients that only check for 2xx need no changes.
     */
    @PostMapping("/orders")
    public ResponseEntity<OrderResponseDto> createOrder(
            @Valid @RequestBody OrderRequestDto request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            Authentication authentication) {

        OrderPlacementService.Placement placement =
                orderPlacementService.place(request.getItems(), authentication.getName(), idempotencyKey);

        OrderResponseDto body = toResponseDto(placement.order());

        if (placement.replayed()) {
            return ResponseEntity.ok()
                    .header("Idempotent-Replay", "true")
                    .body(body);
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(body);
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

        return new OrderResponseDto(order.getId(), order.getStatus(),
                order.getCancelledAt(), order.getCancelReason(), items);
    }

    /**
     * Cancels one of the caller's own orders and returns it, now CANCELLED.
     * <p>
     * {@code 404} if the order does not exist or belongs to someone else (the same answer, so
     * other customers' order ids cannot be probed). {@code 409} if it is already cancelled or
     * has shipped. Admins get no exception here: cancelling is the owner's decision.
     * <p>
     * The body {@code {"reason": "CUSTOMER_REQUEST" | "OUT_OF_STOCK" | "FRAUD_SUSPECTED"}} is
     * optional; no body, or no reason in it, means CUSTOMER_REQUEST. Any other value is a
     * {@code 400}.
     */
    @PostMapping("/orders/{id}/cancel")
    public ResponseEntity<OrderResponseDto> cancelOrder(@PathVariable Integer id,
                                                        @RequestBody(required = false) CancelOrderRequestDTO request,
                                                        Authentication authentication) {
        CancellationReason reason = request != null ? request.reasonOrDefault() : CancellationReason.DEFAULT;
        Order cancelled = orderService.cancelOrder(id, authentication.getName(), reason);
        return ResponseEntity.ok(toResponseDto(cancelled));
    }

    @GetMapping("/orders/{id}")
    public ResponseEntity<OrderResponseDto> getOrderById(@PathVariable Integer id,
                                                         Authentication authentication) {
        return orderService.findOrderVisibleTo(id, CurrentUser.from(authentication))
                .map(order -> ResponseEntity.ok(toResponseDto(order)))   // visible → 200
                .orElse(ResponseEntity.notFound().build());               // missing or not yours → 404
    }
}