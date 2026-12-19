package com.example.loansearch.exception;

/** The package manifest is missing, unreadable, or fails validation. */
public final class ManifestException extends LoanSearchException {

    public ManifestException(String message) {
        super(message);
    }

    public ManifestException(String message, Throwable cause) {
        super(message, cause);
    }
}