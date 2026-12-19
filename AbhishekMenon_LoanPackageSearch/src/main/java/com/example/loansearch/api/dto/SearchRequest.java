package com.example.loansearch.api.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

/** 
 * Query-string parameters of {@code GET /api/search}. {@code page} is zero-based. 
 * Omitted paging values fall * back to the defaults, so clients may send just {@code q}.
 */
public record SearchRequest(
        @NotBlank(message = "q is required") String q,
        @Min(value = 0, message = "page must be >= 0") Integer page,
        @Min(value = 1, message = "size must be between 1 and 100")
        @Max(value = 100, message = "size must be between 1 and 100") Integer size) {

    public static final int DEFAULT_PAGE = 0;
    public static final int DEFAULT_SIZE = 20;

    public SearchRequest {
        page = page == null ? DEFAULT_PAGE : page;
        size = size == null ? DEFAULT_SIZE : size;
    }
}