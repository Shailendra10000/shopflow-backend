package com.shopflow.entity;

import com.shopflow.exception.OrderNotCancellableException;
import jakarta.persistence.*;

import java.time.Instant;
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

    // "default 'PLACED'" so rows that existed before this column get a value when Hibernate
    // adds it (ddl-auto=update) - every one of them was, by definition, a placed order.
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, columnDefinition = "varchar(20) default 'PLACED'")
    private OrderStatus status = OrderStatus.PLACED;

    // Optimistic locking, as on Product. Two concurrent cancels can both read PLACED; only one
    // UPDATE ... WHERE version = ? can succeed, and the loser's whole transaction - including the
    // stock it was about to give back - rolls back. Never set by our code (no setter).
    @Version
    @Column(nullable = false, columnDefinition = "bigint default 0")
    private long version;

    // Audit record of the cancellation: when and why. Both NULL until cancel() sets them, and
    // never changed afterwards because cancel() refuses an order that is no longer PLACED.
    // An Instant (timestamptz in PostgreSQL), unlike createdAt, so the moment is unambiguous
    // whatever the server's time zone - and it is the same value sent as occurredAt in the event.
    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    // A CancellationReason, stored by name - but mapped as a String on purpose, with the enum
    // exposed by getCancelReason(). Two reasons:
    //  - Production briefly stored free-text reasons here. An enum-typed mapping would throw on
    //    loading those rows; CancellationReason.fromStored() reads them instead.
    //  - Hibernate generates CHECK (cancel_reason IN (...)) for any enum-typed attribute, but only
    //    when it CREATES the table, never on production's existing column. Fresh databases would
    //    then reject values production holds. A String mapping keeps both schemas the same.
    @Column(name = "cancel_reason", length = 500)
    private String cancelReason;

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

    public OrderStatus getStatus() {
        return status;
    }

    public long getVersion() {
        return version;
    }

    /**
     * The cancellation rule lives in the entity, like the stock rule on Product: only an order
     * that has not shipped can be cancelled, and only once. There is no status setter, so this
     * is the only way an order becomes CANCELLED.
     * <p>
     * This guards the sequential case (a second cancel after the first committed). The
     * concurrent case is caught by {@code @Version} when the change is flushed.
     */
    public void cancel(CancellationReason reason, Instant at) {
        if (status != OrderStatus.PLACED) {
            throw new OrderNotCancellableException(id, status);
        }
        status = OrderStatus.CANCELLED;
        cancelledAt = at;
        cancelReason = (reason != null ? reason : CancellationReason.DEFAULT).name();
    }

    public Instant getCancelledAt() {
        return cancelledAt;
    }

    /** Null unless cancelled. */
    public CancellationReason getCancelReason() {
        return CancellationReason.fromStored(cancelReason);
    }
}