package com.example.loansearch.api.dto;

import com.example.loansearch.model.PackageManifest.DocumentEntry;

public record DocumentResponse(String id, String title, String type, int startPage, int endPage,
                               String version, String status) {

    public static DocumentResponse from(DocumentEntry entry) {
        return new DocumentResponse(entry.id(), entry.title(), entry.type(), entry.startPage(), entry.endPage(),
                entry.version(), entry.status());
    }
}