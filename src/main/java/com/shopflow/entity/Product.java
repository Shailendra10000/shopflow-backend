package com.shopflow.entity;

import com.shopflow.exception.InsufficientStockException;
import jakarta.persistence.*;

@Entity
@Table(name = "products")
public class Product {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private int id;

    private String name;

    private double price;

    // NEW: how many units can still be sold.
    // "default 0" so existing rows get a value when Hibernate adds the column (ddl-auto=update).
    @Column(nullable = false, columnDefinition = "integer default 0")
    private int stock;

    // NEW: the "stamp" for optimistic locking. Hibernate adds "AND version = ?" to every
    // UPDATE of this row and increments it on success. We never set it ourselves (no setter).
    @Version
    @Column(nullable = false, columnDefinition = "bigint default 0")
    private long version;

    public Product() {
    }

    public Product(String name, double price) {
        this.name = name;
        this.price = price;
    }

    // NEW: the stock rule lives IN the entity: the only way to reduce stock,
    // so nobody can ever make it negative by mistake.
    public void decreaseStock(int quantity) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("Quantity must be positive");
        }
        if (stock < quantity) {
            throw new InsufficientStockException(name, quantity, stock);
        }
        stock -= quantity;
    }

    // The counterpart to decreaseStock: restocking. Kept here for the same reason - stock only
    // changes through a method that validates the change, never through a bare setter.
    public void increaseStock(int quantity) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("Quantity must be positive");
        }
        stock += quantity;
    }

    public int getId() {
        return id;
    }

    public void setId(int id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public double getPrice() {
        return price;
    }

    public void setPrice(double price) {
        this.price = price;
    }

    public int getStock() {
        return stock;
    }

    public long getVersion() {
        return version;
    }
}