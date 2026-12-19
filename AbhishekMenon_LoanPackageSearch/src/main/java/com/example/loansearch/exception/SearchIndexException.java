package com.example.loansearch.exception;

/** The Lucene index could not be built or read. */
public final class SearchIndexException extends LoanSearchException {

    public SearchIndexException(String message, Throwable cause) {
        super(message, cause);
    }
}