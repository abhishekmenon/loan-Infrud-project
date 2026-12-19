package com.example.loansearch.exception;

/** A requested resource (such as the original PDF) does not exist. */
public final class ResourceNotFoundException extends LoanSearchException {

    public ResourceNotFoundException(String message) {
        super(message);
    }
}