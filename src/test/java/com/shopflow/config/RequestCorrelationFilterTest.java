package com.shopflow.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Plain unit test - no Spring context, so it needs neither a database nor Kafka.
 */
class RequestCorrelationFilterTest {

    private final RequestCorrelationFilter filter = new RequestCorrelationFilter();

    /** Guards against one failing test poisoning the next via the thread-local MDC. */
    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void generatesATraceIdAndEchoesItToTheCaller() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/products");
        MockHttpServletResponse response = new MockHttpServletResponse();
        Map<String, String> mdcDuringRequest = new HashMap<>();

        filter.doFilter(request, response, capture(mdcDuringRequest));

        String echoed = response.getHeader("X-Request-Id");
        assertThat(echoed).matches("[0-9a-f]{32}");   // W3C trace-id shape: 32 hex, no dashes
        assertThat(mdcDuringRequest)
                .containsEntry("trace.id", echoed)
                .containsEntry("http.request.method", "GET")
                .containsEntry("url.path", "/products");
    }

    @Test
    void reusesAWellFormedInboundRequestId() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/orders");
        request.addHeader("X-Request-Id", "edge-7f3a.b21_9");
        MockHttpServletResponse response = new MockHttpServletResponse();
        Map<String, String> mdcDuringRequest = new HashMap<>();

        filter.doFilter(request, response, capture(mdcDuringRequest));

        assertThat(mdcDuringRequest).containsEntry("trace.id", "edge-7f3a.b21_9");
        assertThat(response.getHeader("X-Request-Id")).isEqualTo("edge-7f3a.b21_9");
    }

    @Test
    void replacesAnInboundRequestIdThatCouldForgeAHeaderOrALogLine() throws Exception {
        String crlfInjection = "ok\r\nX-Admin: true";
        String tooLong = "a".repeat(65);

        for (String hostile : new String[]{crlfInjection, tooLong, "has spaces", "{\"json\":1}"}) {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", "/products");
            request.addHeader("X-Request-Id", hostile);
            MockHttpServletResponse response = new MockHttpServletResponse();
            Map<String, String> mdcDuringRequest = new HashMap<>();

            filter.doFilter(request, response, capture(mdcDuringRequest));

            assertThat(mdcDuringRequest.get("trace.id"))
                    .as("hostile id %s must not be adopted", hostile)
                    .isNotEqualTo(hostile)
                    .matches("[0-9a-f]{32}");
        }
    }

    @Test
    void clearsTheMdcEvenWhenTheRequestBlowsUp() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/orders");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain exploding = (req, res) -> {
            throw new ServletException("handler failed");
        };

        assertThatThrownBy(() -> filter.doFilter(request, response, exploding))
                .isInstanceOf(ServletException.class);

        // Threads are pooled: a leaked trace.id would be attributed to the next caller.
        assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
    }

    @Test
    void clearsTheMdcAfterASuccessfulRequest() throws Exception {
        filter.doFilter(new MockHttpServletRequest("GET", "/products"),
                new MockHttpServletResponse(),
                capture(new HashMap<>()));

        assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
    }

    /** A chain that snapshots the MDC as the controller would have seen it. */
    private static FilterChain capture(Map<String, String> target) {
        return (req, res) -> {
            Map<String, String> snapshot = MDC.getCopyOfContextMap();
            if (snapshot != null) {
                target.putAll(snapshot);
            }
        };
    }
}
