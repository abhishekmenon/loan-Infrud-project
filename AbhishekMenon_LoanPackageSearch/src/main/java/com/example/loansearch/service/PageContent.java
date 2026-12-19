package com.example.loansearch.service;

/** OCR text of one page. A page is "available" only if it has text; blank and out-of-range pages are not. */
public record PageContent(int number, String text) {

    public static PageContent unavailable(int number) {
        return new PageContent(number, "");
    }

    public boolean available() {
        return !text.isBlank();
    }
}