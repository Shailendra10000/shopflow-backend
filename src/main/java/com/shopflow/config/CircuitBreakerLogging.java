package com.shopflow.config;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;

@Configuration
public class CircuitBreakerLogging {

    private static final Logger log = LoggerFactory.getLogger(CircuitBreakerLogging.class);

    public CircuitBreakerLogging(CircuitBreakerRegistry registry) {
        // breakers that already exist
        registry.getAllCircuitBreakers().forEach(this::listen);
        // breakers created later
        registry.getEventPublisher().onEntryAdded(event -> listen(event.getAddedEntry()));
    }

    private void listen(CircuitBreaker breaker) {
        breaker.getEventPublisher().onStateTransition(event ->
                log.info("CIRCUIT '{}': {} -> {}",
                        event.getCircuitBreakerName(),
                        event.getStateTransition().getFromState(),
                        event.getStateTransition().getToState()));
    }
}