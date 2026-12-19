package com.example.loansearch.exception;

/** The caller supplied a value that violates a business rule (for example a page number below 1). */
public final class InvalidRequestException extends LoanSearchException {

    public InvalidRequestException(String message) {
        super(message);
    }
}