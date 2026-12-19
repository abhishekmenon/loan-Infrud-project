package com.example.loansearch.exception;

/**
 * Root of the application's domain exceptions. It is sealed so the global handler can map every
 * subtype with an exhaustive {@code switch}: adding a new subtype forces a decision on its HTTP mapping.
 */
public abstract sealed class LoanSearchException extends RuntimeException
        permits InvalidRequestException, InvalidSearchQueryException, ManifestException,
                ResourceNotFoundException, SearchIndexException {

    protected LoanSearchException(String message) {
        super(message);
    }

    protected LoanSearchException(String message, Throwable cause) {
        super(message, cause);
    }
}