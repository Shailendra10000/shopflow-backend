package com.shopflow.controller;

import com.shopflow.dto.ProductRequestDTO;
import com.shopflow.dto.ProductResponseDTO;
import com.shopflow.entity.Product;
import com.shopflow.service.ProductService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
public class ProductController {

    private final ProductService productService;

    public ProductController(ProductService productService) {
        this.productService = productService;
    }

    @GetMapping("/products")
    public ResponseEntity<List<ProductResponseDTO>> allProducts() {
        List<ProductResponseDTO> list = productService.getAllProducts().stream()
                .map(this::toDto)
                .toList();
        return ResponseEntity.ok(list);
    }

    // CHANGED: no null check here anymore. A missing product throws ProductNotFoundException
    // in the service, and GlobalExceptionHandler turns it into a 404 ProblemDetail.
    @GetMapping("/products/{id}")
    public ResponseEntity<ProductResponseDTO> getProductById(@PathVariable int id) {
        return ResponseEntity.ok(toDto(productService.getProductById(id)));
    }

    @PostMapping("/products")
    public ResponseEntity<ProductResponseDTO> createProduct(@Valid @RequestBody ProductRequestDTO request) {
        Product product = productService.saveProduct(request.getName(), request.getPrice());
        return ResponseEntity.status(HttpStatus.CREATED).body(toDto(product));
    }

    @DeleteMapping("/products/{id}")
    public ResponseEntity<Void> deleteProduct(@PathVariable int id) {
        productService.deleteProduct(id);          // missing -> 404 via GlobalExceptionHandler
        return ResponseEntity.noContent().build();
    }

    private ProductResponseDTO toDto(Product p) {
        return new ProductResponseDTO(p.getId(), p.getName(), p.getPrice());
    }
}