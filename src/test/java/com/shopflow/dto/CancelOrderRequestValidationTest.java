package com.shopflow.dto;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The reason on POST /orders/{id}/cancel is required (SHOP-202). These are the rules @Valid
 * applies before the controller runs; a violation becomes a 400 with the field named.
 */
class CancelOrderRequestValidationTest {

    private static ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void setUp() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void tearDown() {
        factory.close();
    }

    private static Set<ConstraintViolation<CancelOrderRequestDTO>> validate(String reason) {
        CancelOrderRequestDTO request = new CancelOrderRequestDTO();
        request.setReason(reason);
        return validator.validate(request);
    }

    @Test
    void aReasonIsAccepted() {
        assertThat(validate("Ordered the wrong size")).isEmpty();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   ", "\n\t"})
    void aMissingOrBlankReasonIsRejected(String reason) {
        assertThat(validate(reason))
                .singleElement()
                .satisfies(v -> assertThat(v.getPropertyPath().toString()).isEqualTo("reason"));
    }

    @Test
    void aReasonUpToTheColumnLengthIsAccepted() {
        assertThat(validate("x".repeat(CancelOrderRequestDTO.MAX_REASON_LENGTH))).isEmpty();
    }

    @Test
    void aReasonLongerThanTheColumnIsRejectedRatherThanTruncatedByTheDatabase() {
        assertThat(validate("x".repeat(CancelOrderRequestDTO.MAX_REASON_LENGTH + 1))).hasSize(1);
    }
}
