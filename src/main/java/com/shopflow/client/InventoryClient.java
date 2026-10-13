package com.shopflow.client;

import com.shopflow.exception.InventoryUnavailableException;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.Map;

@Component
public class InventoryClient {

    private static final int MAX_ATTEMPTS = 3;

    private final RestClient restClient;
    private final SimpleCircuitBreaker breaker = new SimpleCircuitBreaker(3, 10_000);  // open after 3 failed calls, for 10 s

    public InventoryClient() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(1));
        factory.setReadTimeout(Duration.ofSeconds(1));

        this.restClient = RestClient.builder()
                .baseUrl("http://localhost:8081")
                .requestFactory(factory)
                .build();
    }

    public int getStock(int productId) {
        if (!breaker.allowRequest()) {
            System.out.println("circuit " + breaker.getState() + ": failing fast, no call made");
            throw new InventoryUnavailableException("Inventory circuit is open", null);
        }

        // allowRequest() moved OPEN -> HALF_OPEN for us, so if the state is
        // HALF_OPEN now, this call is the single trial probe: one attempt only.
        boolean trial = breaker.getState() == SimpleCircuitBreaker.State.HALF_OPEN;
        int attempts = trial ? 1 : MAX_ATTEMPTS;

        RuntimeException lastError = null;

        for (int attempt = 1; attempt <= attempts; attempt++) {
            try {
                int stock = fetchStock(productId);
                breaker.recordSuccess();
                return stock;
            } catch (ResourceAccessException | HttpServerErrorException e) {
                lastError = e;
                System.out.println("getStock attempt " + attempt + "/" + attempts
                        + " failed: " + e.getClass().getSimpleName()
                        + (trial ? " (half-open trial)" : ""));
                if (attempt < attempts) {
                    pause(200L * attempt);
                }
            }
        }

        breaker.recordFailure();
        System.out.println("circuit state after failure: " + breaker.getState());
        throw new InventoryUnavailableException("Inventory service is unavailable", lastError);
    }

    private int fetchStock(int productId) {
        Map<?, ?> body = restClient.get()
                .uri("/stock/{id}", productId)
                .retrieve()
                .body(Map.class);

        return ((Number) body.get("inStock")).intValue();
    }

    private void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InventoryUnavailableException("Interrupted while waiting to retry", e);
        }
    }
}