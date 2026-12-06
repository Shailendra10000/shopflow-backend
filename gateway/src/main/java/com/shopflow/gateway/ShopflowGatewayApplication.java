package com.shopflow.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Single entry point in front of the shopflow service.
 * <p>
 * Routes are declared in application.yml rather than in a Java DSL: they are configuration,
 * they change more often than code, and keeping them in one readable block makes it obvious
 * which paths are exposed. The only Java here is the part that cannot be expressed
 * declaratively - minting a trace id.
 */
@SpringBootApplication
public class ShopflowGatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(ShopflowGatewayApplication.class, args);
    }
}
