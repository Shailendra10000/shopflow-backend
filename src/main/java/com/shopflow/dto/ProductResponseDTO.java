package com.shopflow.dto;

public class ProductResponseDTO {

    private int id;
    private String name;
    private double price;

    public ProductResponseDTO(int id, String name, double price) {
        this.id = id;
        this.name = name;
        this.price = price;
    }

    public int getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public double getPrice() {
        return price;
    }
}
