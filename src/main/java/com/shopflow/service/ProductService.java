package com.shopflow.service;

import com.shopflow.entity.Product;
import com.shopflow.exception.ProductNotFoundException;
import com.shopflow.repository.ProductRepository;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class ProductService {

    private final ProductRepository productRepository;

    public ProductService(ProductRepository productRepository) {
        this.productRepository = productRepository;
    }

    public List<Product> getAllProducts() {
        return productRepository.findAll();
    }

    // CHANGED: throws instead of returning null -> callers can't forget the null check
    public Product getProductById(int id) {
        return productRepository.findById(id)
                .orElseThrow(() -> new ProductNotFoundException(id));
    }

    public Product saveProduct(String name, double price) {
        return productRepository.save(new Product(name, price));
    }

    // CHANGED: throws instead of returning false
    public void deleteProduct(int id) {
        if (!productRepository.existsById(id)) {
            throw new ProductNotFoundException(id);
        }
        productRepository.deleteById(id);
    }
}