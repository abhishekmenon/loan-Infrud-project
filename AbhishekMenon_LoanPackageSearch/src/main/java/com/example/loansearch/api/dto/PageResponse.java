package com.example.loansearch.api.dto;

import com.example.loansearch.service.PageContent;

public record PageResponse(int page, boolean available, String text) {

    public static PageResponse from(PageContent content) {
        return new PageResponse(content.number(), content.available(), content.text());
    }
}