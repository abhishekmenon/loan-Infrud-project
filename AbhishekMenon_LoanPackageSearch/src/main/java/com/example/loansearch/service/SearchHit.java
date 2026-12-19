package com.example.loansearch.service;

public record SearchHit(int page, String documentId, String documentTitle, String documentType,
                        String version, double score, String snippet) {
}