package com.shopflow.entity;

/**
 * Where an order is in its life.
 * <p>
 * Nothing moves an order to SHIPPED or DELIVERED yet - there is no fulfilment flow - but the
 * values exist so the cancellation rule ("only before it ships") is already expressed in terms
 * of them, and a fulfilment ticket only has to set the status.
 * <p>
 * Stored as the name (EnumType.STRING), so reordering or inserting values here never changes
 * what an existing row means.
 */
public enum OrderStatus {
    PLACED,
    SHIPPED,
    DELIVERED,
    CANCELLED
}
