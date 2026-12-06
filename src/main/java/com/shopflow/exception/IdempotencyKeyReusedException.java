package com.shopflow.exception;

// Mapped to 409 Conflict by GlobalExceptionHandler.
//
// The key was already used for a DIFFERENT order. Returning the original would look like a
// success and hide a client bug - two distinct purchases sent under one key, of which only the
// first exists. The key itself is not echoed back: it is the client's to keep track of, and a
// caller-supplied string does not belong in a response body.
public class IdempotencyKeyReusedException extends RuntimeException {

    public IdempotencyKeyReusedException(String key) {
        super("Idempotency-Key '" + key + "' was already used for a different order");
    }
}
