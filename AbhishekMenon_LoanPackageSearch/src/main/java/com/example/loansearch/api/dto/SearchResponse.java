package com.example.loansearch.api.dto;

import com.example.loansearch.index.IndexStatus;
import com.example.loansearch.service.SearchHit;
import com.example.loansearch.service.SearchResult;
import com.example.loansearch.service.SearchTimings;

import java.util.List;

public record SearchResponse(String query, int totalHits, int page, int size, List<Hit> results,
                             IndexStatus status, Timings timings) {

    public record Hit(int page, String documentId, String documentTitle, String documentType,
                      String version, double score, String snippet) {

        static Hit from(SearchHit hit) {
            return new Hit(hit.page(), hit.documentId(), hit.documentTitle(), hit.documentType(),
                    hit.version(), hit.score(), hit.snippet());
        }
    }

    public record Timings(long indexBuildMs, long parseMs, long searchMs, long totalMs) {

        static Timings from(SearchTimings timings) {
            return new Timings(timings.indexBuildMs(), timings.parseMs(), timings.searchMs(), timings.totalMs());
        }
    }

    public static SearchResponse from(SearchResult result) {
        return new SearchResponse(result.query(), result.totalHits(), result.page(), result.size(),
                result.hits().stream().map(Hit::from).toList(), result.status(), Timings.from(result.timings()));
    }
}