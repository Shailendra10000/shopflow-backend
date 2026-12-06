package com.shopflow.service;

import com.shopflow.dto.OrderItemRequestDTO;
import com.shopflow.entity.Order;
import com.shopflow.exception.IdempotencyKeyReusedException;
import com.shopflow.exception.InvalidIdempotencyKeyException;
import com.shopflow.repository.OrderRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Makes placing an order safe to retry.
 * <p>
 * A client that sends the same {@code Idempotency-Key} twice gets the same order back instead
 * of a second one. Without it, a double-click, an impatient user or a dropped connection
 * mid-request produces two orders and takes stock twice - which is what this endpoint did
 * before, demonstrably: the same request sent twice returned ids 9309 and 9310.
 * <p>
 * The key is optional. A request without one behaves exactly as it always has, so no existing
 * caller breaks; clients opt in by sending the header.
 * <p>
 * <strong>Why this is a separate bean from {@link OrderService}.</strong> The duplicate is
 * caught by a unique constraint, which means the transaction that hit it is already marked
 * rollback-only - the recovering read has to run in a different transaction. This class is
 * deliberately NOT {@code @Transactional}, so each call it makes gets its own. Putting the
 * same logic inside OrderService would not work: a method calling another method on its own
 * bean bypasses the proxy, and {@code createOrder} would quietly run with no transaction at
 * all, undoing the atomicity between the order and the stock it takes.
 */
@Service
public class OrderPlacementService {

    /** Whether the order was created now, or is an earlier one returned again. */
    public record Placement(Order order, boolean replayed) {
    }

    private static final Logger log = LoggerFactory.getLogger(OrderPlacementService.class);

    /**
     * Same shape as the trace id: a bounded, printable token. The value is stored, indexed and
     * echoed in errors, so an unbounded one is a way to write arbitrary data into the table.
     */
    private static final Pattern SAFE_KEY = Pattern.compile("[A-Za-z0-9._:-]{1,64}");

    private final OrderService orderService;
    private final OrderRepository orderRepository;

    public OrderPlacementService(OrderService orderService, OrderRepository orderRepository) {
        this.orderService = orderService;
        this.orderRepository = orderRepository;
    }

    public Placement place(List<OrderItemRequestDTO> items, String username, String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            // No key: the old behaviour, duplicates and all. Nothing is written to the two new
            // columns, so these rows stay NULL and never collide with each other.
            return new Placement(orderService.createOrder(items, username, null, null), false);
        }

        String key = idempotencyKey.trim();
        if (!SAFE_KEY.matcher(key).matches()) {
            // Rejected rather than ignored. Silently dropping a malformed key would leave the
            // client believing its retries are safe when they are not.
            throw new InvalidIdempotencyKeyException(key.length());
        }

        String fingerprint = fingerprint(items);

        // The common case for a retry: the first attempt already committed.
        Optional<Order> alreadyPlaced = this.orderRepository.findByUsernameAndIdempotencyKey(username, key);
        if (alreadyPlaced.isPresent()) {
            log.info("Replaying order {} for idempotency key", alreadyPlaced.get().getId());
            return new Placement(sameRequestOrThrow(alreadyPlaced.get(), fingerprint, key), true);
        }

        try {
            return new Placement(orderService.createOrder(items, username, key, fingerprint), false);
        } catch (DataIntegrityViolationException raced) {
            // Two retries arrived close enough together that both passed the read above. The
            // constraint rejected the loser, and the winner's order is the right answer - the
            // caller asked for one order and there is exactly one.
            Order winner = this.orderRepository.findByUsernameAndIdempotencyKey(username, key)
                    // No row with this key means the violation was something else entirely -
                    // a genuine data problem, which must not be reported as a replay.
                    .orElseThrow(() -> raced);
            log.info("Concurrent retry lost the race; returning order {}", winner.getId());
            return new Placement(sameRequestOrThrow(winner, fingerprint, key), true);
        }
    }

    /**
     * A key stands for one request. Reusing it for different items is a client bug, and
     * answering with the original order would hide it behind a plausible-looking success.
     */
    private static Order sameRequestOrThrow(Order existing, String fingerprint, String key) {
        if (!fingerprint.equals(existing.getRequestFingerprint())) {
            throw new IdempotencyKeyReusedException(key);
        }
        return existing;
    }

    /**
     * Identifies the request by what it asks for, not by its bytes. Items are sorted and
     * reduced to id:quantity pairs, so the same order expressed with the items in a different
     * sequence, or with different JSON formatting, still counts as the same request.
     */
    private static String fingerprint(List<OrderItemRequestDTO> items) {
        String canonical = items.stream()
                .sorted(Comparator.comparing(OrderItemRequestDTO::getProductId))
                .map(item -> item.getProductId() + ":" + item.getQuantity())
                .collect(Collectors.joining(","));
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            // SHA-256 is required of every JVM.
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }
}
