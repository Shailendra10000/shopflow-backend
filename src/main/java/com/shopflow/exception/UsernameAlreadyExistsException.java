package com.shopflow.exception;

// Domain exception: says WHAT went wrong in business terms (not "SQL error 23505").
// Mapped to 409 Conflict by GlobalExceptionHandler.
public class UsernameAlreadyExistsException extends RuntimeException {

    public UsernameAlreadyExistsException(String username) {
        super("Username '" + username + "' is already taken");
    }
}