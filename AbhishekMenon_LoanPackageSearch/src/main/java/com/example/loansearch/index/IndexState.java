package com.example.loansearch.index;

/** Point-in-time description of the index; {@code detail} carries the reason for a non-READY status. */
public record IndexState(IndexStatus status, String detail, long indexedPages, long buildMillis) {

    public static IndexState notBuilt() {
        return new IndexState(IndexStatus.NOT_BUILT, "", 0, 0);
    }

    public static IndexState ocrMissing() {
        return new IndexState(IndexStatus.OCR_MISSING, "OCR file not found", 0, 0);
    }

    public static IndexState ready(long indexedPages, long buildMillis) {
        return new IndexState(IndexStatus.READY, "", indexedPages, buildMillis);
    }

    public static IndexState failed(String detail) {
        return new IndexState(IndexStatus.ERROR, detail, 0, 0);
    }
}