package com.shopflow.gateway;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * End-to-end: a real request goes through the real gateway to a real upstream.
 * <p>
 * The upstream is the JDK's own HttpServer rather than WireMock or a Testcontainer, so the
 * test needs no extra dependency and no Docker, and it can record exactly which headers the
 * gateway forwarded - which is the thing worth asserting.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class GatewayRoutingTest {

    private static HttpServer upstream;

    /** What the upstream actually received, in arrival order. */
    private static final List<String> forwardedRequestIds = Collections.synchronizedList(new ArrayList<>());
    private static final List<String> forwardedPaths = Collections.synchronizedList(new ArrayList<>());

    /** Resolved by @Value rather than @LocalServerPort: the property name is stable across versions. */
    @Value("${local.server.port}")
    private int gatewayPort;

    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeAll
    static void startUpstream() throws IOException {
        upstream = HttpServer.create(new InetSocketAddress(0), 0);
        upstream.createContext("/", exchange -> {
            String inboundId = exchange.getRequestHeaders().getFirst("X-Request-Id");
            forwardedRequestIds.add(String.valueOf(inboundId));
            forwardedPaths.add(exchange.getRequestURI().getPath());

            byte[] body = "{\"upstream\":\"reached\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            // The real service echoes the id back on its own response, because it runs the
            // same correlation filter. The stub has to do that too: without it the duplicate
            // response header this guards against cannot be reproduced, which is exactly how
            // it reached production unnoticed.
            if (inboundId != null) {
                exchange.getResponseHeaders().add("X-Request-Id", inboundId);
            }
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        upstream.start();
    }

    @AfterAll
    static void stopUpstream() {
        upstream.stop(0);
    }

    @DynamicPropertySource
    static void pointRouteAtStub(DynamicPropertyRegistry registry) {
        registry.add("SHOPFLOW_URI", () -> "http://localhost:" + upstream.getAddress().getPort());
    }

    @BeforeEach
    void resetRecordings() {
        forwardedRequestIds.clear();
        forwardedPaths.clear();
    }

    @Test
    void routesAMappedPathToTheServiceAndMintsATraceId() throws Exception {
        HttpResponse<String> response = get("/products", null);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("upstream");
        assertThat(forwardedPaths).containsExactly("/products");

        String echoed = response.headers().firstValue("X-Request-Id").orElseThrow();
        assertThat(echoed).matches("[0-9a-f]{32}");
        // The whole point: the id the caller sees is the id the service logged under.
        assertThat(forwardedRequestIds).containsExactly(echoed);
    }

    /**
     * Found in production by the Postman suite, not by this test class: the gateway sets
     * X-Request-Id before forwarding, and the proxy then copies the service's identical header
     * back, so a proxied response carried it twice. The values matched, but a client reading
     * "the" header got both joined together.
     * <p>
     * The stub upstream now echoes the id for the same reason - a stub that does not behave
     * like the real service cannot catch this.
     */
    @Test
    void returnsExactlyOneRequestIdHeaderEvenThoughBothApplicationsSetIt() throws Exception {
        HttpResponse<String> response = get("/products", "dedupe-check-1");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(forwardedRequestIds)
                .as("the service must have seen it, so it echoes it and creates the duplicate")
                .containsExactly("dedupe-check-1");
        assertThat(response.headers().allValues("X-Request-Id"))
                .as("DedupeResponseHeader should collapse these to one")
                .containsExactly("dedupe-check-1");
    }

    @Test
    void forwardsACallerSuppliedTraceIdUnchanged() throws Exception {
        HttpResponse<String> response = get("/orders", "edge-7f3a.b21_9");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(forwardedRequestIds).containsExactly("edge-7f3a.b21_9");
        assertThat(response.headers().firstValue("X-Request-Id")).hasValue("edge-7f3a.b21_9");
    }

    @Test
    void replacesAHostileTraceIdBeforeItReachesTheService() throws Exception {
        HttpResponse<String> response = get("/products", "a".repeat(65));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(forwardedRequestIds).hasSize(1);
        assertThat(forwardedRequestIds.get(0))
                .as("an over-long id must not be passed downstream")
                .matches("[0-9a-f]{32}");
    }

    @Test
    void doesNotProxyAnUnmappedPath() throws Exception {
        HttpResponse<String> response = get("/internal/secret", null);

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(forwardedPaths)
                .as("an unrouted path must never reach the service")
                .isEmpty();
    }

    @Test
    void servesItsOwnHealthWithoutProxyingIt() throws Exception {
        HttpResponse<String> response = get("/actuator/health", null);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("UP");
        assertThat(forwardedPaths).isEmpty();
    }

    /**
     * The probe paths in k8s/gateway-deployment.yaml. They only exist because
     * management.endpoint.health.probes.enabled is set, and a wrong or missing path here is a
     * CrashLoopBackOff in the cluster rather than a visible error, so it is worth pinning.
     */
    @Test
    void exposesTheKubernetesProbeGroups() throws Exception {
        for (String probe : new String[]{"/actuator/health/readiness", "/actuator/health/liveness"}) {
            HttpResponse<String> response = get(probe, null);

            assertThat(response.statusCode()).as("%s must answer 200", probe).isEqualTo(200);
            assertThat(response.body()).contains("UP");
        }
        assertThat(forwardedPaths).isEmpty();
    }

    private HttpResponse<String> get(String path, String requestId) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + this.gatewayPort + path))
                .GET();
        if (requestId != null) {
            request.header("X-Request-Id", requestId);
        }
        return this.client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
