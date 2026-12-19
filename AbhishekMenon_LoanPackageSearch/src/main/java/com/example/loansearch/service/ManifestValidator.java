package com.example.loansearch.service;

import com.example.loansearch.exception.ManifestException;
import com.example.loansearch.model.PackageManifest;
import com.example.loansearch.model.PackageManifest.DocumentEntry;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.List;

/** Enforces the manifest's structural rules: every document has a sane page range and no two ranges overlap. */
@Component
public class ManifestValidator {

    public void validate(PackageManifest manifest) {
        if (manifest.documents() == null) {
            throw new ManifestException("documents is required");
        }
        int previousEnd = 0;
        for (DocumentEntry document : sortedByStartPage(manifest.documents())) {
            requireValidRange(document);
            if (document.startPage() <= previousEnd) {
                throw new ManifestException("Overlapping document page ranges at " + document.id());
            }
            previousEnd = document.endPage();
        }
    }

    private static List<DocumentEntry> sortedByStartPage(List<DocumentEntry> documents) {
        return documents.stream().sorted(Comparator.comparingInt(DocumentEntry::startPage)).toList();
    }

    private static void requireValidRange(DocumentEntry document) {
        if (document.startPage() < 1 || document.endPage() < document.startPage()) {
            throw new ManifestException("Invalid page range for " + document.id());
        }
    }
}