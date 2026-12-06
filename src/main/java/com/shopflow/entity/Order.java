package com.shopflow.entity;

import jakarta.persistence.*;

import java.time.LocalDateTime;
import java.util.List;

@Entity
@Table(
        name = "orders",
        // The constraint is what actually makes the endpoint idempotent. Checking for an
        // existing key in Java first is a read that two concurrent retries both pass, so the
        // database has to be the thing that refuses the second insert.
        //
        // Scoped to (user_id, idempotency_key) and NOT to the key alone. A global constraint
        // would mean one customer reusing another's key gets that customer's order returned to
        // them - an idempotency feature that leaks order history.
        //
        // Rows without a key hold NULL, and PostgreSQL permits any number of NULLs in a unique
        // index, so every order placed before this existed is unaffected.
        uniqueConstraints = @UniqueConstraint(
                name = "uk_orders_user_idempotency_key",
                columnNames = {"user_id", "idempotency_key"}
        )
)
public class Order {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private int id;

    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL)
    private List<OrderItem> orderItems;

    @ManyToOne
    @JoinColumn(name = "user_id")
    private User user;

    /** Null for an order placed without an Idempotency-Key, which stays the default. */
    @Column(name = "idempotency_key", length = 64, updatable = false)
    private String idempotencyKey;

    /**
     * Hash of the items the key was first used with. Lets a replay tell "the same request
     * again" from "a different request reusing the key" - the second is a client bug, and
     * answering it with someone else's order would hide it.
     */
    @Column(name = "request_fingerprint", length = 64, updatable = false)
    private String requestFingerprint;

    public Order() {
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public Order(List<OrderItem> orderItems) {
        this.orderItems = orderItems;
    }

    public int getId() {
        return id;
    }

    public List<OrderItem> getOrderItems() {
        return orderItems;
    }

    public void setOrderItems(List<OrderItem> orderItems) {
        this.orderItems = orderItems;
    }

    public User getUser() {
        return user;
    }

    public void setUser(User user) {
        this.user = user;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public String getRequestFingerprint() {
        return requestFingerprint;
    }

    /**
     * Set once, when the order is created, and never updated - both columns are
     * updatable = false, so the record of what a key was used for cannot drift.
     */
    public void markIdempotent(String idempotencyKey, String requestFingerprint) {
        this.idempotencyKey = idempotencyKey;
        this.requestFingerprint = requestFingerprint;
    }
}