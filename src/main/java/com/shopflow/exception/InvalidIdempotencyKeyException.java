package com.shopflow.exception;

// Mapped to 400 Bad Request by GlobalExceptionHandler.
//
// Rejected rather than ignored. A client that sends a malformed key and gets a 201 would
// believe its retries are safe when nothing is deduplicating them, which is a worse outcome
// than being told the header is wrong.
//
// Only the length is reported: the key is stored, indexed and compared, so the message does
// not repeat a caller-supplied string back out.
public class InvalidIdempotencyKeyException extends RuntimeException {

    public InvalidIdempotencyKeyException(int length) {
        super("Idempotency-Key must be 1-64 characters of A-Z a-z 0-9 . _ : - (received "
                + length + " characters)");
    }
}
