package com.shopflow.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Puts request context into the MDC so that every log line written while handling a request
 * carries the same trace id, and writes one summary line per request when it finishes.
 * <p>
 * The MDC keys are Elastic Common Schema field names. The ECS formatter nests dotted keys,
 * so {@code trace.id} is emitted as {@code {"trace":{"id":"..."}}} - a real ECS field rather
 * than an ad-hoc one. See logback-spring.xml.
 * <p>
 * Ordered at {@link Ordered#HIGHEST_PRECEDENCE}, which puts it outside Spring Security's
 * chain (order -100). That matters twice: a request rejected by authentication still gets a
 * trace id, and the MDC is cleaned up on every exit path including those rejections.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestCorrelationFilter extends OncePerRequestFilter {

    public static final String TRACE_ID = "trace.id";

    /** Set by {@link JwtAuthFilter} once the caller is known; cleared here. */
    public static final String USER_NAME = "user.name";

    static final String HTTP_METHOD = "http.request.method";
    static final String URL_PATH = "url.path";
    static final String REQUEST_ID_HEADER = "X-Request-Id";

    private static final Logger log = LoggerFactory.getLogger(RequestCorrelationFilter.class);

    /**
     * A caller-supplied id is echoed into a response header and written into every log line
     * for the request, so it is accepted only in this shape. Anything else is replaced
     * rather than rejected: a bad header should not fail an otherwise valid request.
     */
    private static final Pattern SAFE_TRACE_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {

        String traceId = resolveTraceId(request.getHeader(REQUEST_ID_HEADER));
        long startedAt = System.nanoTime();

        MDC.put(TRACE_ID, traceId);
        MDC.put(HTTP_METHOD, request.getMethod());
        MDC.put(URL_PATH, request.getRequestURI());

        // Must happen before the chain runs: once the response is committed headers are frozen.
        response.setHeader(REQUEST_ID_HEADER, traceId);

        try {
            filterChain.doFilter(request, response);
        } finally {
            if (!isProbe(request)) {
                long durationMs = millisSince(startedAt);
                // The key-value pairs keep their Java type in JSON, which MDC could not do -
                // it holds strings only, so a status would be queried as "409" not 409.
                // The message repeats them because the plain-text pattern used in the local
                // profile does not render key-value pairs, and "request handled" on its own
                // tells a developer nothing.
                log.atInfo()
                        .addKeyValue("http.response.status_code", response.getStatus())
                        .addKeyValue("shopflow.duration_ms", durationMs)
                        .log("{} {} -> {} in {}ms", request.getMethod(), request.getRequestURI(),
                                response.getStatus(), durationMs);
            }
            // Servlet containers reuse threads. A leaked MDC would attribute the next
            // request on this thread to the previous caller.
            MDC.clear();
        }
    }

    /** Reuse the caller's id when it is well formed, so a trace survives across services. */
    private static String resolveTraceId(String supplied) {
        if (supplied != null && SAFE_TRACE_ID.matcher(supplied).matches()) {
            return supplied;
        }
        // 32 hex chars: same shape as a W3C trace-id, so adopting OpenTelemetry later
        // does not change the field's format.
        return UUID.randomUUID().toString().replace("-", "");
    }

    private static long millisSince(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    /**
     * Health and metrics endpoints are scraped every few seconds. A summary line for each
     * would bury real traffic, so probes keep their MDC but get no access log.
     */
    private static boolean isProbe(HttpServletRequest request) {
        return request.getRequestURI().startsWith("/actuator");
    }
}
