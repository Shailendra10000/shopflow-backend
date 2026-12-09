package com.shopflow.exception;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import tools.jackson.databind.exc.InvalidFormatException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * One place that turns exceptions from ANY controller into a consistent error response:
 * ProblemDetail (RFC 9457) -> {"type","title","status","detail","instance", ...}.
 * <p>
 * Extends ResponseEntityExceptionHandler so Spring's own errors (unknown URL, wrong HTTP
 * method, unreadable JSON...) also get proper 4xx ProblemDetail responses instead of
 * falling into the catch-all at the bottom.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    // ---------- 400: @Valid failed -> tell the client WHICH fields are wrong ----------
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
                                                                  HttpHeaders headers,
                                                                  HttpStatusCode status,
                                                                  WebRequest request) {
        Map<String, String> errors = new LinkedHashMap<>();
        ex.getBindingResult().getFieldErrors()
                .forEach(fe -> errors.putIfAbsent(fe.getField(), fe.getDefaultMessage()));

        ProblemDetail pd = ex.getBody();          // Spring already built a 400 ProblemDetail
        pd.setTitle("Invalid request");
        pd.setDetail("Request validation failed");
        pd.setProperty("errors", errors);
        return ResponseEntity.status(status).headers(headers).body(pd);
    }

    // ---------- 400: unreadable body. Same status as Spring's default; a better message when ----------
    // the problem is an unknown enum value (e.g. a cancel reason), so the client learns what IS
    // accepted instead of a bare "Failed to read request".
    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(HttpMessageNotReadableException ex,
                                                                  HttpHeaders headers,
                                                                  HttpStatusCode status,
                                                                  WebRequest request) {
        if (ex.getMostSpecificCause() instanceof InvalidFormatException bad
                && bad.getTargetType() != null && bad.getTargetType().isEnum()) {
            String accepted = Arrays.stream(bad.getTargetType().getEnumConstants())
                    .map(Object::toString)
                    .collect(Collectors.joining(", "));
            ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
                    "'" + bad.getValue() + "' is not an accepted value. Accepted: " + accepted);
            pd.setTitle("Invalid request");
            return ResponseEntity.badRequest().headers(headers).body(pd);
        }
        return super.handleHttpMessageNotReadable(ex, headers, status, request);
    }

    // ---------- 404: the thing asked for does not exist ----------
    @ExceptionHandler(ProductNotFoundException.class)
    public ProblemDetail handleProductNotFound(ProductNotFoundException ex) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
        pd.setTitle("Product not found");
        return pd;
    }

    // Also covers "exists but is not yours" - see OrderNotFoundException.
    @ExceptionHandler(OrderNotFoundException.class)
    public ProblemDetail handleOrderNotFound(OrderNotFoundException ex) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
        pd.setTitle("Order not found");
        return pd;
    }

    // ---------- 409: valid request, but it conflicts with the current state ----------
    @ExceptionHandler(OrderNotCancellableException.class)
    public ProblemDetail handleOrderNotCancellable(OrderNotCancellableException ex) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        pd.setTitle("Order cannot be cancelled");
        return pd;
    }

    @ExceptionHandler(UsernameAlreadyExistsException.class)
    public ProblemDetail handleUsernameTaken(UsernameAlreadyExistsException ex) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        pd.setTitle("Username taken");
        return pd;
    }

    @ExceptionHandler(InsufficientStockException.class)
    public ProblemDetail handleInsufficientStock(InsufficientStockException ex) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        pd.setTitle("Insufficient stock");
        return pd;
    }

    // 409: one Idempotency-Key, two different orders. Logged at warn because it means a
    // client is generating keys wrongly, which makes its retries unsafe.
    @ExceptionHandler(IdempotencyKeyReusedException.class)
    public ProblemDetail handleIdempotencyKeyReused(IdempotencyKeyReusedException ex) {
        log.warn("Idempotency key reused for a different request: {}", ex.getMessage());
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                "This Idempotency-Key was already used for a different order. "
                        + "Use a new key for a new order, and reuse a key only when retrying the same one.");
        pd.setTitle("Idempotency key reused");
        return pd;
    }

    // ---------- 400: the request is malformed in a way @Valid cannot see ----------
    @ExceptionHandler(InvalidIdempotencyKeyException.class)
    public ProblemDetail handleInvalidIdempotencyKey(InvalidIdempotencyKeyException ex) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
        pd.setTitle("Invalid Idempotency-Key");
        return pd;
    }

    // The database refused (e.g. two registrations of the same name at the same instant).
    // Log the real cause; never send SQL details to the client.
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ProblemDetail handleDataConflict(DataIntegrityViolationException ex) {
        log.warn("Data integrity violation: {}", ex.getMostSpecificCause().getMessage());
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                "The request conflicts with existing data");
        pd.setTitle("Conflict");
        return pd;
    }

    // ---------- 503: a dependency is down (inventory-service / circuit breaker open) ----------
    @ExceptionHandler(InventoryUnavailableException.class)
    public ProblemDetail handleInventoryUnavailable(InventoryUnavailableException ex) {
        log.warn("Inventory unavailable: {}", ex.getMessage());
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                "Stock check is temporarily unavailable. Please try again shortly.");
        pd.setTitle("Service unavailable");
        return pd;
    }

    // ---------- 500: anything we did not expect. Log everything, reveal nothing. ----------
    @ExceptionHandler(Exception.class)
    public ProblemDetail handleUnexpected(Exception ex) {
        log.error("Unexpected error", ex);        // full stack trace goes to the LOGS only
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR,
                "Something went wrong. Please try again later.");
        pd.setTitle("Internal error");
        return pd;
    }

    // 409: optimistic lock conflict: someone else changed the same row first (@Version mismatch)
    @ExceptionHandler(OptimisticLockingFailureException.class)
    public ProblemDetail handleOptimisticLock(OptimisticLockingFailureException ex) {
        log.info("Optimistic lock conflict: {}", ex.getMessage());
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                "This item was just updated by another order. Please try again.");
        pd.setTitle("Concurrent update");
        return pd;
    }


}