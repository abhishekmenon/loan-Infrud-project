package com.example.loansearch.api.dto;

import com.example.loansearch.index.IndexState;
import com.example.loansearch.index.IndexStatus;
import com.fasterxml.jackson.annotation.JsonInclude;

public record IndexStatusResponse(IndexStatus status, @JsonInclude(JsonInclude.Include.NON_EMPTY) String detail,
                                  long indexedPages, long indexBuildMs, String memoryBound) {

    static final String MEMORY_BOUND =
            "In-memory Lucene index holds at most one stored document per non-empty OCR page; "
                    + "it is rebuilt atomically when the OCR file or manifest changes.";

    public static IndexStatusResponse from(IndexState state) {
        return new IndexStatusResponse(state.status(), state.detail(), state.indexedPages(),
                state.buildMillis(), MEMORY_BOUND);
    }
}