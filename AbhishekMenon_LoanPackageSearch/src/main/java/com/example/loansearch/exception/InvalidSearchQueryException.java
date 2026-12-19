package com.example.loansearch.exception;

/** The search expression is blank or cannot be parsed by the query language. */
public final class InvalidSearchQueryException extends LoanSearchException {

    public InvalidSearchQueryException(String message) {
        super(message);
    }

    public InvalidSearchQueryException(String message, Throwable cause) {
        super(message, cause);
    }
}