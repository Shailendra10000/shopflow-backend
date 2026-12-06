package com.shopflow.gateway;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Mints the trace id for the whole system.
 * <p>
 * Because the gateway is the first thing a request touches, this is the right place to decide
 * what the trace id is. It then does three things with it: puts it in the MDC so the gateway's
 * own ECS logs carry it, writes it onto the <em>forwarded</em> request so the downstream
 * service adopts the same id, and echoes it to the caller so a bug report can quote it.
 * <p>
 * A deliberate duplicate of the service's filter of the same name. The two applications are
 * built and deployed separately, and a shared library for one class would couple their release
 * cycles for no real benefit.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestCorrelationFilter extends OncePerRequestFilter {

    static final String REQUEST_ID_HEADER = "X-Request-Id";
    static final String TRACE_ID = "trace.id";
    static final String HTTP_METHOD = "http.request.method";
    static final String URL_PATH = "url.path";

    private static final Logger log = LoggerFactory.getLogger(RequestCorrelationFilter.class);

    /**
     * The id is echoed into a response header and forwarded to a downstream service, so a
     * caller-supplied value is only honoured in this shape. Anything else is replaced rather
     * than rejected - a malformed header should not fail an otherwise valid request.
     */
    private static final Pattern SAFE_TRACE_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {

        String supplied = request.getHeader(REQUEST_ID_HEADER);
        String traceId = resolveTraceId(supplied);
        long startedAt = System.nanoTime();

        MDC.put(TRACE_ID, traceId);
        MDC.put(HTTP_METHOD, request.getMethod());
        MDC.put(URL_PATH, request.getRequestURI());

        // Set on the real response, before the chain: headers freeze once the response is
        // committed, and for a proxied request that happens as the body is streamed back.
        response.setHeader(REQUEST_ID_HEADER, traceId);

        // Only wrap when the forwarded request would otherwise carry the wrong id - either
        // nothing at all, or a value we just rejected. A caller who sent a good id needs no
        // wrapper, since the original header is already forwarded as-is.
        HttpServletRequest forwarded = traceId.equals(supplied)
                ? request
                : new TraceIdRequest(request, traceId);

        // The service runs this same filter and sets the header on its own response, which the
        // proxy then copies onto ours - so the caller used to receive X-Request-Id twice. The
        // wrapper drops any later attempt to write it, keeping the value set just above.
        HttpServletResponse single = new SingleTraceIdResponse(response);

        try {
            filterChain.doFilter(forwarded, single);
        } finally {
            if (!isProbe(request)) {
                long durationMs = (System.nanoTime() - startedAt) / 1_000_000;
                log.atInfo()
                        .addKeyValue("http.response.status_code", response.getStatus())
                        .addKeyValue("shopflow.duration_ms", durationMs)
                        .log("{} {} -> {} in {}ms", request.getMethod(), request.getRequestURI(),
                                response.getStatus(), durationMs);
            }
            // Tomcat pools threads: a leaked trace id would be attributed to the next caller.
            MDC.clear();
        }
    }

    private static String resolveTraceId(String supplied) {
        if (supplied != null && SAFE_TRACE_ID.matcher(supplied).matches()) {
            return supplied;
        }
        // 32 hex characters, the shape of a W3C trace-id, so moving to OpenTelemetry later
        // would not change the format of the field.
        return UUID.randomUUID().toString().replace("-", "");
    }

    private static boolean isProbe(HttpServletRequest request) {
        return request.getRequestURI().startsWith("/actuator");
    }

    /**
     * Keeps exactly one X-Request-Id on the response.
     * <p>
     * Both applications set this header, so a proxied response carried it twice: once from
     * this filter and once copied back from the service. The values always matched, but a
     * client reading "the" header got both joined with a comma.
     * <p>
     * The id this filter already set wins, because the gateway is what mints it. Note that
     * Spring Cloud Gateway's own DedupeResponseHeader filter cannot fix this: the two writes
     * happen in different layers, and a route filter sees only the functional ServerResponse,
     * not the raw servlet response written here.
     */
    private static final class SingleTraceIdResponse extends HttpServletResponseWrapper {

        private SingleTraceIdResponse(HttpServletResponse response) {
            super(response);
        }

        @Override
        public void addHeader(String name, String value) {
            if (!REQUEST_ID_HEADER.equalsIgnoreCase(name)) {
                super.addHeader(name, value);
            }
        }

        @Override
        public void setHeader(String name, String value) {
            if (!REQUEST_ID_HEADER.equalsIgnoreCase(name)) {
                super.setHeader(name, value);
            }
        }
    }

    /**
     * Makes the forwarded request look as though the caller had sent the right id. The proxy
     * reads the outgoing headers from whatever request object travels down the filter chain,
     * so overriding the three header accessors is what gets the id to the next service.
     */
    private static final class TraceIdRequest extends HttpServletRequestWrapper {

        private final String traceId;

        private TraceIdRequest(HttpServletRequest request, String traceId) {
            super(request);
            this.traceId = traceId;
        }

        @Override
        public String getHeader(String name) {
            return REQUEST_ID_HEADER.equalsIgnoreCase(name) ? this.traceId : super.getHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            return REQUEST_ID_HEADER.equalsIgnoreCase(name)
                    ? Collections.enumeration(List.of(this.traceId))
                    : super.getHeaders(name);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            Set<String> names = new LinkedHashSet<>(Collections.list(super.getHeaderNames()));
            // Header names are case-insensitive: adding "X-Request-Id" when the caller sent
            // "x-request-id" would forward the header twice.
            boolean alreadyNamed = names.stream().anyMatch(REQUEST_ID_HEADER::equalsIgnoreCase);
            if (!alreadyNamed) {
                names.add(REQUEST_ID_HEADER);
            }
            return Collections.enumeration(names);
        }
    }
}
