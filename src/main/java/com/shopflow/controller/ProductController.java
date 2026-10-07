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

    private ProductService productService;

    public ProductController(ProductService productService) {
        this.productService = productService;
    }


    @GetMapping("/products")
     public ResponseEntity<List<ProductResponseDTO>> allproducts (){

         List<Product> allProducts = productService.getAllProducts();
        List<ProductResponseDTO> list = allProducts.stream()
                .map(p -> new ProductResponseDTO(p.getId(), p.getName(), p.getPrice())).toList();
        return ResponseEntity.ok(list);
    }

    @GetMapping("/products/{id}")
    public ResponseEntity<Object> getProductById(@PathVariable int id) {
        Product productById = productService.getProductById(id);
        if ( productById == null){
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body("Product with id " + id + " not found ");
        }
        ProductResponseDTO productResponseDTO = new ProductResponseDTO(productById.getId(), productById.getName(), productById.getPrice());

        return ResponseEntity.ok(productResponseDTO);
    }

    @PostMapping("/products")
    public ResponseEntity<ProductResponseDTO> createProduct(@Valid @RequestBody ProductRequestDTO request) {

        Product product = productService.saveProduct(request.getName(), request.getPrice());

        ProductResponseDTO productResponseDTO = new ProductResponseDTO(product.getId(), product.getName(), product.getPrice());
        return  ResponseEntity.status(HttpStatus.CREATED).body(productResponseDTO);
    }

    @DeleteMapping("/products/{id}")
    public ResponseEntity<Object> deleteProduct(@PathVariable int id) {
        boolean deleted = productService.deleteProduct(id);

        if (!deleted) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body("Product with id " + id + " not found");
        }

        return ResponseEntity.status(HttpStatus.NO_CONTENT).build();
    }

}
