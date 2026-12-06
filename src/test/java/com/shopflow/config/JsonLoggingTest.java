package com.shopflow.config;

import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.json.JsonParserFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies that logback-spring.xml really is wired up: that the file is found, that the
 * no-profile branch selects the JSON appender, and that what reaches stdout is parseable
 * ECS rather than a pattern layout.
 * <p>
 * Deliberately bootstrapped from a bare @Configuration rather than the real application
 * class, so no autoconfiguration runs and the test needs neither PostgreSQL nor Kafka.
 * Spring still initialises the logging system, which is the part under test.
 */
@SpringBootTest(classes = JsonLoggingTest.NoBeans.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class JsonLoggingTest {

    @Configuration
    static class NoBeans {
    }

    @Test
    @SuppressWarnings("unchecked")
    void logsAreEcsJsonAndCarryMdcContextAsNestedFields() {
        PrintStream realOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();

        String line;
        try {
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            MDC.put(RequestCorrelationFilter.TRACE_ID, "0123456789abcdef0123456789abcdef");
            MDC.put(RequestCorrelationFilter.USER_NAME, "alice");

            Logger log = LoggerFactory.getLogger(JsonLoggingTest.class);
            log.atWarn().addKeyValue("http.response.status_code", 409).log("stock conflict");
        } finally {
            MDC.clear();
            System.setOut(realOut);
        }

        line = captured.toString(StandardCharsets.UTF_8).strip();
        assertThat(line)
                .as("a pattern layout would not start with '{' - the JSON appender is not active")
                .startsWith("{");

        Map<String, Object> json = JsonParserFactory.getJsonParser().parseMap(line);

        // Core ECS shape.
        assertThat(json).containsKey("@timestamp");
        assertThat(json.get("message")).isEqualTo("stock conflict");
        assertThat((Map<String, Object>) json.get("log"))
                .containsEntry("level", "WARN")
                .containsEntry("logger", JsonLoggingTest.class.getName());
        assertThat((Map<String, Object>) json.get("ecs")).containsEntry("version", "8.11");

        // service.* identity, from application.properties.
        assertThat((Map<String, Object>) json.get("service"))
                .containsEntry("name", "shopflow-demo")
                .containsEntry("environment", "local");

        // Dotted MDC keys must land as nested ECS objects, not flat "trace.id" strings.
        assertThat((Map<String, Object>) json.get("trace"))
                .containsEntry("id", "0123456789abcdef0123456789abcdef");
        assertThat((Map<String, Object>) json.get("user")).containsEntry("name", "alice");

        // SLF4J key-value pairs keep their Java type; MDC could only have given "409".
        assertThat((Map<String, Object>) json.get("http"))
                .extracting("response")
                .extracting("status_code")
                .isEqualTo(409);
    }

    @Test
    void stackTracesStayInsideTheJsonObject() {
        PrintStream realOut = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            LoggerFactory.getLogger(JsonLoggingTest.class)
                    .error("boom", new IllegalStateException("inner cause"));
        } finally {
            System.setOut(realOut);
        }

        // The whole event, stack trace included, must be ONE line. A multi-line stack trace
        // would be shipped as many unparseable records.
        List<String> lines = captured.toString(StandardCharsets.UTF_8).strip().lines().toList();
        assertThat(lines).hasSize(1);

        @SuppressWarnings("unchecked")
        Map<String, Object> error =
                (Map<String, Object>) JsonParserFactory.getJsonParser().parseMap(lines.get(0)).get("error");
        assertThat(error)
                .containsEntry("type", "java.lang.IllegalStateException")
                .containsEntry("message", "inner cause");
        assertThat((String) error.get("stack_trace")).contains("IllegalStateException");
    }
}
