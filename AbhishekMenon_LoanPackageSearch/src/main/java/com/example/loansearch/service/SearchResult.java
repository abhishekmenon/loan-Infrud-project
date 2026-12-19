package com.example.loansearch.service;

import com.example.loansearch.index.IndexStatus;

import java.util.List;

public record SearchResult(String query, int totalHits, int page, int size, List<SearchHit> hits,
                           IndexStatus status, SearchTimings timings) {

    /** Result for a package whose index cannot be used (for example because the OCR file is missing). */
    public static SearchResult withoutIndex(String query, int page, int size, IndexStatus status, SearchTimings timings) {
        return new SearchResult(query, 0, page, size, List.of(), status, timings);
    }
}