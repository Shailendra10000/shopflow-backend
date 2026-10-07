package com.shopflow.service;


import com.shopflow.entity.Product;
import com.shopflow.repository.ProductRepository;

import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;


@Service
public class ProductService {

    private ProductRepository productRepository;


    public ProductService(ProductRepository productRepository) {
        this.productRepository = productRepository;
    }

    public List<Product> getAllProducts(){
        List<Product> allProducts = productRepository.findAll();
        return allProducts;

    }

    public Product getProductById(int id){
        Optional<Product> productById = productRepository.findById(id);
        return productById.orElse(null);
    }


    public Product saveProduct(String name , double price){
                   Product newProduct = new Product(name , price);
        Product savedProduct = productRepository.save(newProduct);
        return savedProduct;
    }

    public boolean deleteProduct(int id) {
        if (!productRepository.existsById(id)) {
            return false;
        }
        productRepository.deleteById(id);
        return true;
    }
}
