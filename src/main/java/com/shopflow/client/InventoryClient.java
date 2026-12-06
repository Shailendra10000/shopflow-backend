package com.shopflow.client;

import com.shopflow.exception.InventoryUnavailableException;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.Map;

@Component
public class InventoryClient {

    private static final Logger log = LoggerFactory.getLogger(InventoryClient.class);

    private final RestClient restClient;

    public InventoryClient(@Value("${inventory.base-url}") String baseUrl) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(1));
        factory.setReadTimeout(Duration.ofSeconds(1));

        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .build();
    }

    @Retry(name = "inventory", fallbackMethod = "stockFallback")
    @CircuitBreaker(name = "inventory")
    public int getStock(int productId) {
        log.debug("Checking inventory for product {}", productId);
        Map<?, ?> body = restClient.get()
                .uri("/stock/{id}", productId)
                .retrieve()
                .body(Map.class);

        return ((Number) body.get("inStock")).intValue();
    }

    // Same parameters as getStock, plus the exception.
    // Runs when retries are used up, or when the circuit is open.
    private int stockFallback(int productId, Throwable cause) {
        // The cause type is the operationally useful part: ResourceAccessException means the
        // service is slow or down, CallNotPermittedException means the breaker is already open.
        log.warn("Inventory stock check failed for product {}: {}",
                productId, cause.getClass().getSimpleName());
        throw new InventoryUnavailableException("Inventory service is unavailable", cause);
    }
}